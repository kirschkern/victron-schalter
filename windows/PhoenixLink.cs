using System;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Storage.Streams;

namespace VictronSchalter
{
    internal sealed class PhoenixLink
    {
        private static readonly Guid ServiceId = Channel(1);
        private static readonly Guid ControlId = Channel(2);
        private static readonly Guid CommandId = Channel(3);
        private static readonly Guid BulkId = Channel(4);

        // Bluetooth meldet Antworten auf einem eigenen Thread.
        private readonly object readLock = new object();
        private PhoenixReplies replies;
        private TaskCompletionSource<PhoenixMode> reading;
        private PhoenixMode expected;
        private GattCharacteristic control;
        private GattCharacteristic command;
        private bool writeAttempted;

        internal async Task<PhoenixMode> RunAsync(string deviceId, bool toggle, CancellationToken stop)
        {
            try
            {
                using (var setup = CancellationTokenSource.CreateLinkedTokenSource(stop))
                {
                    setup.CancelAfter(TimeSpan.FromSeconds(18));
                    var token = setup.Token;
                    using (var device = await BluetoothLEDevice.FromIdAsync(deviceId).AsTask(token))
                    {
                        if (device == null)
                            throw new IOException("Adapter nicht verfügbar. Bluetooth und Kopplung prüfen.");

                        var services = await device.GetGattServicesForUuidAsync(ServiceId, BluetoothCacheMode.Uncached).AsTask(token);
                        Check(services.Status, "Victron-Dienst lesen");
                        try
                        {
                            var service = services.Services.FirstOrDefault();
                            if (service == null)
                                throw new IOException("Das gewählte Gerät hat keinen passenden Victron-Dienst.");

                            return await RunSessionAsync(service, toggle, setup, stop);
                        }
                        finally
                        {
                            foreach (var service in services.Services) service.Dispose();
                        }
                    }
                }
            }
            catch (Exception error)
            {
                if (stop.IsCancellationRequested) throw;

                string message = error is OperationCanceledException
                    ? "Keine rechtzeitige Bluetooth-Antwort. Andere Victron-Apps trennen und Reichweite prüfen."
                    : error.Message;
                if (writeAttempted) message = "Schaltzustand unbestätigt. " + message;
                throw new IOException(message, error);
            }
        }

        private async Task<PhoenixMode> RunSessionAsync(GattDeviceService service, bool toggle,
            CancellationTokenSource setup, CancellationToken stop)
        {
            var token = setup.Token;
            var result = await service.GetCharacteristicsAsync(BluetoothCacheMode.Cached).AsTask(token);
            Check(result.Status, "Victron-Kanäle lesen");
            control = result.Characteristics.FirstOrDefault(item => item.Uuid == ControlId);
            command = result.Characteristics.FirstOrDefault(item => item.Uuid == CommandId);
            var bulk = result.Characteristics.FirstOrDefault(item => item.Uuid == BulkId);
            if (control == null || command == null)
                throw new IOException("Dem Adapter fehlen die benötigten Victron-Kanäle.");

            var channels = new[] { control, command, bulk }.Where(item => item != null).ToArray();
            try
            {
                foreach (var channel in channels) await SubscribeAsync(channel, token);

                // Sitzungsaufbau in derselben Reihenfolge wie in PhoenixLink.java.
                await WriteAsync(control, "fa80ff", token);
                await WriteAsync(control, "f980", token);
                await WriteAsync(control, "01", token);
                await WriteAsync(command, "01", token);
                await WriteAsync(command, "0300", token);
                await WriteAsync(command, "060082189342102703010303", token);
                setup.CancelAfter(Timeout.Infinite);

                var mode = await ReadModeAsync(PhoenixMode.Unknown, stop);
                if (!toggle) return mode;

                var target = mode == PhoenixMode.Off ? PhoenixMode.On : PhoenixMode.Off;

                // Ein Schaltbefehl pro Klick. Danach nur das Modusregister abfragen.
                using (var write = CancellationTokenSource.CreateLinkedTokenSource(stop))
                {
                    write.CancelAfter(TimeSpan.FromSeconds(8));
                    string packet = PhoenixReplies.WriteCommand(target);
                    write.Token.ThrowIfCancellationRequested();
                    writeAttempted = true;
                    await WriteAsync(command, packet, write.Token);
                }

                return await ReadModeAsync(target, stop);
            }
            finally
            {
                foreach (var channel in channels) channel.ValueChanged -= Receive;
            }
        }

        private async Task<PhoenixMode> ReadModeAsync(PhoenixMode target, CancellationToken stop)
        {
            var response = new TaskCompletionSource<PhoenixMode>(TaskCreationOptions.RunContinuationsAsynchronously);
            lock (readLock)
            {
                replies = new PhoenixReplies();
                expected = target;
                reading = response;
            }

            try
            {
                using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop))
                {
                    deadline.CancelAfter(TimeSpan.FromSeconds(8));
                    while (!response.Task.IsCompleted)
                    {
                        await WriteAsync(command, PhoenixReplies.ReadCommand, deadline.Token);
                        await WriteAsync(control, "f941", deadline.Token);
                        await Task.WhenAny(response.Task, Task.Delay(1200, deadline.Token));
                        deadline.Token.ThrowIfCancellationRequested();
                    }

                    return await response.Task;
                }
            }
            finally
            {
                lock (readLock) reading = null;
            }
        }

        private async Task SubscribeAsync(GattCharacteristic channel, CancellationToken token)
        {
            var flags = channel.CharacteristicProperties;
            var option = GattClientCharacteristicConfigurationDescriptorValue.None;
            if ((flags & GattCharacteristicProperties.Notify) != 0)
                option = GattClientCharacteristicConfigurationDescriptorValue.Notify;
            else if ((flags & GattCharacteristicProperties.Indicate) != 0)
                option = GattClientCharacteristicConfigurationDescriptorValue.Indicate;

            if (option == GattClientCharacteristicConfigurationDescriptorValue.None)
            {
                if (channel.Uuid == ControlId) throw new IOException("Der Adapter sendet keine Bluetooth-Antworten.");
                return;
            }

            channel.ValueChanged += Receive;
            Check(await channel.WriteClientCharacteristicConfigurationDescriptorAsync(option).AsTask(token),
                "Bluetooth-Antworten aktivieren");
        }

        private void Receive(GattCharacteristic channel, GattValueChangedEventArgs args)
        {
            lock (readLock)
            {
                if (reading == null || reading.Task.IsCompleted) return;

                using (var reader = DataReader.FromBuffer(args.CharacteristicValue))
                {
                    var data = new byte[reader.UnconsumedBufferLength];
                    reader.ReadBytes(data);
                    var mode = channel.Uuid == ControlId
                        ? PhoenixReplies.ReadControl(data)
                        : replies.Append(data, channel.Uuid == CommandId);

                    if (mode != PhoenixMode.Unknown && (expected == PhoenixMode.Unknown || mode == expected))
                        reading.TrySetResult(mode);
                }
            }
        }

        private static async Task WriteAsync(GattCharacteristic channel, string hex, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            var flags = channel.CharacteristicProperties;
            var option = (flags & GattCharacteristicProperties.Write) != 0
                ? GattWriteOption.WriteWithResponse
                : GattWriteOption.WriteWithoutResponse;

            using (var writer = new DataWriter())
            {
                for (int i = 0; i < hex.Length; i += 2)
                    writer.WriteByte(Convert.ToByte(hex.Substring(i, 2), 16));

                Check(await channel.WriteValueAsync(writer.DetachBuffer(), option).AsTask(token), "Bluetooth-Befehl senden");
            }
        }

        private static void Check(GattCommunicationStatus status, string action)
        {
            if (status != GattCommunicationStatus.Success)
                throw new IOException(string.Format("{0} fehlgeschlagen ({1}).", action, status));
        }

        private static Guid Channel(int number)
        {
            return new Guid("306b000" + number + "-b081-4037-83dc-e59fcc3cdfd0");
        }
    }
}
