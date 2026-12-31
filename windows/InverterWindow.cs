using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Windows.Devices.Bluetooth;
using Windows.Devices.Enumeration;

namespace VictronSchalter
{
    internal sealed class InverterWindow : Form
    {
        private static readonly Color Canvas = Color.FromArgb(48, 48, 48);
        private static readonly Color Tile = Color.FromArgb(59, 59, 59);
        private static readonly Color Ink = Color.FromArgb(241, 241, 241);
        private static readonly Color Muted = Color.FromArgb(189, 189, 189);
        private static readonly string DeviceFile = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "VictronSchalter", "adapter.txt");

        private readonly ComboBox devices = new ComboBox();
        private readonly TextBox pin = new TextBox();
        private readonly PowerButton power = new PowerButton();
        private readonly Label mode;
        private readonly Label status;
        private readonly Button scan;
        private readonly Button connect;
        private readonly Button refresh;
        private readonly Button headerSettings;
        private readonly TableLayoutPanel layout;
        private readonly TableLayoutPanel adapterPanel;
        private CancellationTokenSource operation;
        private string deviceId;
        private PhoenixMode observed;

        internal InverterWindow()
        {
            Text = "Inverter-Schalter";
            Font = new Font("Segoe UI", 10);
            AutoScaleMode = AutoScaleMode.Dpi;
            BackColor = Canvas;
            ForeColor = Ink;
            StartPosition = FormStartPosition.CenterScreen;
            FormBorderStyle = FormBorderStyle.None;
            ClientSize = new Size(380, 420);

            layout = new TableLayoutPanel { ColumnCount = 1, RowCount = 6, Dock = DockStyle.Fill, Padding = new Padding(12, 12, 12, 16) };
            foreach (int height in new[] { 48, 160, 37, 58, 34, 0 })
                layout.RowStyles.Add(new RowStyle(SizeType.Absolute, height));
            Controls.Add(layout);

            // Kopf und Schalter übernehmen Farben, Größen und Anordnung der Android-App.
            var title = TextLabel("Inverter", 21, Ink);
            Point dragOrigin = Point.Empty;
            title.MouseDown += (_, e) => { if (e.Button == MouseButtons.Left) dragOrigin = e.Location; };
            title.MouseMove += (_, e) =>
            {
                if (e.Button == MouseButtons.Left)
                    Location = new Point(Left + e.X - dragOrigin.X, Top + e.Y - dragOrigin.Y);
            };
            headerSettings = MakeButton("⚙", Canvas, (_, __) => SetSettingsVisible(!adapterPanel.Visible));
            headerSettings.Font = new Font("Segoe UI Symbol", 19);
            headerSettings.AccessibleName = "Einstellungen";
            var close = MakeButton("×", Canvas, (_, __) => Close());
            close.Font = new Font("Segoe UI", 23);
            close.AccessibleName = "App schließen";
            var header = new TableLayoutPanel { RowCount = 1, ColumnCount = 3, Dock = DockStyle.Fill, Margin = Padding.Empty };
            header.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 44));
            header.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            header.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 44));
            header.Controls.Add(headerSettings, 0, 0);
            header.Controls.Add(title, 1, 0);
            header.Controls.Add(close, 2, 0);
            layout.Controls.Add(header, 0, 0);

            power.Anchor = AnchorStyles.None;
            power.Size = new Size(132, 132);
            power.Click += async (_, __) => await RunAsync(token => ReadModeAsync(true, token));
            layout.Controls.Add(power, 0, 1);
            mode = TextLabel("", 15, Ink);
            layout.Controls.Add(mode, 0, 2);
            status = TextLabel("", 10, Muted);
            status.AccessibleName = "Bluetooth-Status";
            layout.Controls.Add(status, 0, 3);
            refresh = MakeButton("Modus lesen", Tile, async (_, __) => await RunAsync(token => ReadModeAsync(false, token)));
            refresh.Anchor = AnchorStyles.None;
            refresh.Width = 128;
            layout.Controls.Add(refresh, 0, 4);

            // Bluetooth-Einrichtung hinter dem Zahnrad.
            adapterPanel = new TableLayoutPanel
            {
                RowCount = 4, ColumnCount = 2, Dock = DockStyle.Fill, Margin = new Padding(0, 10, 0, 0),
                Padding = new Padding(10), BackColor = Tile
            };
            adapterPanel.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            adapterPanel.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            foreach (int height in new[] { 34, 32, 34, 33 })
                adapterPanel.RowStyles.Add(new RowStyle(SizeType.Absolute, height));

            scan = MakeButton("Victron suchen", Canvas, async (_, __) => await RunAsync(ScanAsync));
            var windowsSettings = MakeButton("Windows-Bluetooth", Canvas, (_, __) => OpenSettings());
            adapterPanel.Controls.Add(scan, 0, 0);
            adapterPanel.Controls.Add(windowsSettings, 1, 0);
            devices.DropDownStyle = ComboBoxStyle.DropDownList;
            devices.Dock = DockStyle.Fill;
            devices.AccessibleName = "Victron-Adapter";
            devices.SelectedIndexChanged += (_, __) =>
            {
                pin.Clear();
                if (operation != null) return;
                status.Text = "Adapter ausgewählt. Klicke auf „Verbinden“.";
                UpdateActions();
            };
            adapterPanel.Controls.Add(devices, 0, 1);
            adapterPanel.SetColumnSpan(devices, 2);

            var pinLabel = TextLabel("Bluetooth-PIN (optional)", 9, Ink);
            adapterPanel.Controls.Add(pinLabel, 0, 2);
            pin.MaxLength = 6;
            pin.Dock = DockStyle.Fill;
            pin.UseSystemPasswordChar = true;
            pin.AccessibleName = "Bluetooth-PIN";
            adapterPanel.Controls.Add(pin, 1, 2);
            connect = MakeButton("Verbinden", Canvas, async (_, __) => await RunAsync(ConnectAsync));
            adapterPanel.Controls.Add(connect, 0, 3);
            adapterPanel.SetColumnSpan(connect, 2);
            layout.Controls.Add(adapterPanel, 0, 5);

            ShowMode(PhoenixMode.Unknown);
            UpdateActions();
            var saved = LoadDeviceId();
            SetSettingsVisible(saved == null);
            Shown += async (_, __) =>
            {
                if (saved == null) await RunAsync(ScanAsync);
                else
                {
                    deviceId = saved;
                    await RunAsync(token => ReadModeAsync(false, token));
                }
            };
        }

        private void SetSettingsVisible(bool visible)
        {
            adapterPanel.Visible = visible;
            layout.RowStyles[5].Height = visible ? 171 : 0;
            int height = layout.RowStyles.Cast<RowStyle>().Sum(row => (int)row.Height) + layout.Padding.Vertical;
            ClientSize = new Size(ClientSize.Width, height);
        }

        private async Task RunAsync(Func<CancellationToken, Task> action)
        {
            if (operation != null) return;

            using (var request = new CancellationTokenSource())
            {
                operation = request;
                UpdateActions();
                try
                {
                    await action(request.Token);
                }
                catch (Exception error)
                {
                    if (!request.IsCancellationRequested)
                        status.Text = error is UnauthorizedAccessException
                            ? "Windows verweigert den Bluetooth-Zugriff."
                            : error.Message;
                }
                finally
                {
                    operation = null;
                    if (!IsDisposed) UpdateActions();
                }
            }
        }

        private async Task ScanAsync(CancellationToken stop)
        {
            status.Text = "Victron-Geräte werden gesucht …";
            var found = await VictronDiscovery.ScanAsync(stop);
            VictronDevice[] paired;
            using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop))
            {
                deadline.CancelAfter(TimeSpan.FromSeconds(5));
                var nearby = await DeviceInformation.FindAllAsync(
                    BluetoothLEDevice.GetDeviceSelectorFromPairingState(true)).AsTask(deadline.Token);
                paired = nearby.Where(device => device.Id == deviceId || IsVictronName(device.Name))
                    .Select(device => new VictronDevice { Id = device.Id, Name = device.Name }).ToArray();
            }

            stop.ThrowIfCancellationRequested();
            devices.Items.Clear();
            devices.Items.AddRange(paired.Concat(found.Where(item => string.IsNullOrWhiteSpace(item.Name)
                || !paired.Any(device => string.Equals(device.Name, item.Name, StringComparison.OrdinalIgnoreCase)))).ToArray());
            devices.SelectedIndex = devices.Items.Count == 1 ? 0 : -1;
            status.Text = devices.Items.Count == 0
                ? "Kein Victron-Gerät empfangen. Trenne VictronConnect am Handy und suche in Adapternähe erneut."
                : "Wähle den Inverter und klicke auf „Verbinden“.";
        }

        private static bool IsVictronName(string name)
        {
            return new[] { "Victron", "Inverter", "VE.Direct" }
                .Any(part => name.IndexOf(part, StringComparison.OrdinalIgnoreCase) >= 0);
        }

        private async Task ConnectAsync(CancellationToken stop)
        {
            var selected = (VictronDevice)devices.SelectedItem;
            var enteredPin = pin.Text.Trim();
            pin.Clear();
            if (enteredPin.Length != 0 && (enteredPin.Length != 6 || enteredPin.Any(value => value < '0' || value > '9')))
            {
                status.Text = "Die Bluetooth-PIN besteht aus sechs Ziffern.";
                return;
            }

            status.Text = "Bluetooth-Verbindung wird eingerichtet …";
            deviceId = null;
            ShowMode(PhoenixMode.Unknown);
            using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(stop))
            {
                deadline.CancelAfter(TimeSpan.FromSeconds(45));
                try
                {
                    deviceId = await VictronDiscovery.ConnectAsync(selected, enteredPin, deadline.Token);
                }
                catch (OperationCanceledException)
                {
                    if (stop.IsCancellationRequested) throw;
                    throw new IOException("Die Kopplung hat zu lange gedauert. Suche erneut nach dem Adapter.");
                }
            }

            await ReadModeAsync(false, stop);
            SetSettingsVisible(false);
        }

        private async Task ReadModeAsync(bool toggle, CancellationToken stop)
        {
            if (deviceId == null) return;

            status.Text = toggle ? "Inverter wird geschaltet …" : "Betriebsmodus wird gelesen …";
            ShowMode(PhoenixMode.Unknown);
            var result = await new PhoenixLink().RunAsync(deviceId, toggle, stop);
            stop.ThrowIfCancellationRequested();
            ShowMode(result);
            status.Text = string.Empty;

            try
            {
                if (LoadDeviceId() != deviceId)
                {
                    Directory.CreateDirectory(Path.GetDirectoryName(DeviceFile));
                    File.WriteAllText(DeviceFile, deviceId);
                }
            }
            catch (Exception error)
            {
                if (!(error is IOException || error is UnauthorizedAccessException)) throw;
                status.Text = "Adapter konnte nicht gespeichert werden.";
            }
        }

        private static string LoadDeviceId()
        {
            try
            {
                return File.Exists(DeviceFile) ? File.ReadAllText(DeviceFile) : null;
            }
            catch (Exception error)
            {
                if (!(error is IOException || error is UnauthorizedAccessException)) throw;
                return null;
            }
        }

        private void OpenSettings()
        {
            try
            {
                Process.Start(new ProcessStartInfo("ms-settings:bluetooth") { UseShellExecute = true });
            }
            catch (System.ComponentModel.Win32Exception)
            {
                status.Text = "Öffne in Windows die Einstellungen für Bluetooth und Geräte.";
            }
        }

        private void ShowMode(PhoenixMode value)
        {
            observed = value;
            power.SetMode(value);
            switch (value)
            {
                case PhoenixMode.On: mode.Text = "An"; break;
                case PhoenixMode.Off: mode.Text = "Aus"; break;
                case PhoenixMode.Eco: mode.Text = "ECO"; break;
                default: mode.Text = "Modus unbekannt"; break;
            }
        }

        private void UpdateActions()
        {
            bool idle = operation == null;
            scan.Enabled = devices.Enabled = pin.Enabled = idle;
            connect.Enabled = idle && devices.SelectedItem != null;
            refresh.Enabled = idle && deviceId != null;
            power.Enabled = idle && observed != PhoenixMode.Unknown;
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            base.OnFormClosing(e);
            if (!e.Cancel && operation != null) operation.Cancel();
        }

        private static Label TextLabel(string caption, float size, Color color)
        {
            return new Label
            {
                Text = caption, Font = new Font("Segoe UI", size), ForeColor = color,
                TextAlign = ContentAlignment.MiddleCenter, Dock = DockStyle.Fill, Margin = Padding.Empty
            };
        }

        private static Button MakeButton(string caption, Color color, EventHandler click)
        {
            var button = new Button
            {
                Text = caption, BackColor = color, ForeColor = Ink, Dock = DockStyle.Fill,
                FlatStyle = FlatStyle.Flat, Margin = new Padding(2)
            };
            button.FlatAppearance.BorderSize = 0;
            button.Click += click;
            return button;
        }

        [STAThread]
        private static void Main()
        {
            // Zwei Fenster dürfen dieselbe Bluetooth-Sitzung nicht gleichzeitig aufbauen.
            bool first;
            using (var instance = new Mutex(true, @"Local\VictronSchalter", out first))
            {
                if (!first)
                {
                    MessageBox.Show("Der Inverter-Schalter ist bereits geöffnet.", "Inverter-Schalter");
                    return;
                }

                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                using (var window = new InverterWindow()) Application.Run(window);
                instance.ReleaseMutex();
            }
        }
    }
}
