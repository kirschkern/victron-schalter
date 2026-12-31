package local.victronschalter;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;

import java.util.List;

@SuppressLint("MissingPermission")
final class SolarReadout {
    record Packet(BluetoothDevice device, String name, byte[] data) {
        String address() {
            return device.getAddress();
        }
    }

    interface Listener {
        void received(Packet packet);
        void scanFailed();
    }

    private final BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback callback;

    SolarReadout(Context context) {
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
    }

    boolean bluetoothEnabled() {
        return adapter != null && adapter.isEnabled();
    }

    boolean running() {
        return callback != null;
    }

    boolean start(Listener listener) {
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return false;

        callback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (callback != this) return;

                ScanRecord record = result.getScanRecord();
                if (record == null) return;
                byte[] data = record.getManufacturerSpecificData(VictronReadout.COMPANY);
                if (data != null) listener.received(new Packet(result.getDevice(), record.getDeviceName(), data));
            }

            @Override
            public void onScanFailed(int errorCode) {
                if (callback != this) return;
                callback = null;
                scanner = null;
                listener.scanFailed();
            }
        };

        // Instant Readout empfangen, ohne eine Verbindung zum Gerät aufzubauen.
        ScanFilter filter = new ScanFilter.Builder().setManufacturerData(VictronReadout.COMPANY,
                new byte[]{VictronReadout.PRODUCT_ADVERTISEMENT}).build();
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build();
        try {
            scanner.startScan(List.of(filter), settings, callback);
            return true;
        } catch (IllegalStateException | SecurityException ex) {
            stop();
            return false;
        }
    }

    void stop() {
        ScanCallback active = callback;
        callback = null;
        if (scanner != null && active != null) {
            try {
                scanner.stopScan(active);
            } catch (IllegalStateException | SecurityException ignored) {
                // Bluetooth oder die Freigabe kann während der Suche wegfallen.
            }
        }
        scanner = null;
    }
}
