using System;
using System.Collections.Concurrent;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Enumeration;
using Windows.Foundation;

namespace VictronSchalter
{
    internal sealed class VictronDevice
    {
        internal ulong Address { get; set; }
        internal BluetoothAddressType AddressType { get; set; }
        internal string Name { get; set; }
        internal string Id { get; set; }

        public override string ToString()
        {
            return string.IsNullOrWhiteSpace(Name) ? "Victron (" + Address.ToString("X12") + ")" : Name;
        }
    }

    internal static class VictronDiscovery
    {
        // Dieselbe Victron-Herstellerkennung wie in VictronReadout.java.
        private const ushort Company = 0x02E1;
        private static readonly Guid Service = new Guid("306b0001-b081-4037-83dc-e59fcc3cdfd0");

        internal static async Task<VictronDevice[]> ScanAsync(CancellationToken stop)
        {
            var found = new ConcurrentDictionary<ulong, VictronDevice>();
            var seenNames = new ConcurrentDictionary<ulong, string>();
            var watcher = new BluetoothLEAdvertisementWatcher { ScanningMode = BluetoothLEScanningMode.Active };
            var stopped = new TaskCompletionSource<BluetoothError>(TaskCreationOptions.RunContinuationsAsynchronously);
            TypedEventHandler<BluetoothLEAdvertisementWatcher, BluetoothLEAdvertisementReceivedEventArgs> receive = (_, args) =>
            {
                var name = args.Advertisement.LocalName ?? string.Empty;
                if (!string.IsNullOrWhiteSpace(name)) seenNames[args.BluetoothAddress] = name;

                if (args.Advertisement.ManufacturerData.Any(item => item.CompanyId == Company)
                    || args.Advertisement.ServiceUuids.Contains(Service)
                    || name.IndexOf("Victron", StringComparison.OrdinalIgnoreCase) >= 0
                    || name.IndexOf("Inverter", StringComparison.OrdinalIgnoreCase) >= 0
                    || name.IndexOf("VE.Direct", StringComparison.OrdinalIgnoreCase) >= 0)
                    found.TryAdd(args.BluetoothAddress, new VictronDevice
                    {
                        Address = args.BluetoothAddress, AddressType = args.BluetoothAddressType
                    });
            };
            TypedEventHandler<BluetoothLEAdvertisementWatcher, BluetoothLEAdvertisementWatcherStoppedEventArgs> finish =
                (_, args) => stopped.TrySetResult(args.Error);

            watcher.Received += receive;
            watcher.Stopped += finish;
            try
            {
                watcher.Start();
                await Task.WhenAny(Task.Delay(8000, stop), stopped.Task);
                stop.ThrowIfCancellationRequested();
                if (stopped.Task.IsCompleted && stopped.Task.Result != BluetoothError.Success)
                    throw new InvalidOperationException("Bluetooth-Suche fehlgeschlagen: " + stopped.Task.Result + ".");

                return found.Values.Select(device =>
                {
                    string name;
                    if (seenNames.TryGetValue(device.Address, out name)) device.Name = name;
                    return device;
                }).OrderBy(device => device.ToString()).ToArray();
            }
            finally
            {
                watcher.Received -= receive;
                watcher.Stopped -= finish;
                watcher.Stop();
            }
        }

        internal static async Task<string> ConnectAsync(VictronDevice selection, string pin, CancellationToken stop)
        {
            using (var device = selection.Id != null
                ? await BluetoothLEDevice.FromIdAsync(selection.Id).AsTask(stop)
                : await BluetoothLEDevice.FromBluetoothAddressAsync(selection.Address, selection.AddressType).AsTask(stop))
            {
                if (device == null) throw new InvalidOperationException("Adapter nicht erreichbar. Suche erneut nach Geräten.");

                var pairing = device.DeviceInformation.Pairing;
                if (!pairing.IsPaired)
                {
                    var result = string.IsNullOrEmpty(pin)
                        ? await pairing.PairAsync().AsTask(stop)
                        : await PairWithPinAsync(pairing.Custom, pin, stop);
                    if (result.Status != DevicePairingResultStatus.Paired && result.Status != DevicePairingResultStatus.AlreadyPaired)
                        throw new InvalidOperationException("Windows konnte den Inverter nicht per Bluetooth koppeln (" + result.Status + ").");
                }

                return device.DeviceId;
            }
        }

        private static async Task<DevicePairingResult> PairWithPinAsync(DeviceInformationCustomPairing pairing,
            string pin, CancellationToken stop)
        {
            TypedEventHandler<DeviceInformationCustomPairing, DevicePairingRequestedEventArgs> confirm = (_, args) =>
            {
                if (args.PairingKind == DevicePairingKinds.ProvidePin) args.Accept(pin);
                else if (args.PairingKind == DevicePairingKinds.ConfirmOnly) args.Accept();
            };
            pairing.PairingRequested += confirm;
            try
            {
                return await pairing.PairAsync(DevicePairingKinds.ProvidePin | DevicePairingKinds.ConfirmOnly).AsTask(stop);
            }
            finally
            {
                pairing.PairingRequested -= confirm;
            }
        }
    }
}
