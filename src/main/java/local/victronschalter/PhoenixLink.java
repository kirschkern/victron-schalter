package local.victronschalter;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.UUID;

@SuppressLint("MissingPermission")
final class PhoenixLink extends BluetoothGattCallback {
    interface Result {
        void finish(int mode, String error, boolean changed, boolean writeUnconfirmed, String packetTrace);
    }

    private enum Phase { OPEN, READ, WRITE, VERIFY }
    static final int TOGGLE = -2;

    private static final UUID SERVICE = uuid(1);
    private static final UUID CONTROL = uuid(2);
    private static final UUID COMMAND = uuid(3);
    private static final UUID BULK = uuid(4);
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Queue<Runnable> queue = new ArrayDeque<>();
    private final Queue<String> packetTrace = new ArrayDeque<>();
    private final PhoenixMode.Replies replies = new PhoenixMode.Replies();
    // App und Timer teilen sich den Adapter. Zugriffe laufen auf dem Hauptthread.
    private static PhoenixLink active;
    private final int requestedMode;
    private final Result result;
    private Context context;
    private BluetoothDevice device;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic control;
    private BluetoothGattCharacteristic command;
    private BluetoothGattCharacteristic bulk;
    private Phase phase = Phase.OPEN;
    private boolean inFlight;
    private boolean closed;
    private boolean writeAttempted;
    private boolean connected;
    private boolean waitingForAdapter;
    private int controlPackets;
    private int dataPackets;
    private String operation = "Verbindung";
    private String connectionHistory = "";
    private int observed = PhoenixMode.UNKNOWN;
    private int target = PhoenixMode.UNKNOWN;

    PhoenixLink(int requestedMode, Result result) {
        this.requestedMode = requestedMode;
        this.result = result;
    }

    static boolean isBusy() {
        return active != null;
    }

    void open(Context context, BluetoothDevice device) {
        if (isBusy()) throw new IllegalStateException("Adapter belegt");
        active = this;
        this.context = context.getApplicationContext();
        this.device = device;
        startConnection();
    }

    private void startConnection() {
        if (closed) return;
        operation = waitingForAdapter ? "Warte auf Adapter" : "Direkte Verbindung";

        try {
            gatt = device.connectGatt(context, waitingForAdapter, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                connectionFailed("kein GATT-Client");
                return;
            }
            armTimeout(waitingForAdapter ? 12000 : 7000);
        } catch (SecurityException | IllegalStateException ex) {
            fail("Android konnte Bluetooth nicht starten.");
        }
    }

    private void connectionFailed(String reason) {
        connectionHistory += operation + ": " + reason + ". ";
        if (connected || waitingForAdapter) {
            fail(connected ? "Bluetooth-Verbindung abgebrochen." : "Keine Bluetooth-Verbindung zum Adapter.");
            return;
        }

        // Nur vor dem ersten Verbindungsaufbau erneut versuchen. Android wartet dann auf den Adapter.
        waitingForAdapter = true;
        main.removeCallbacks(timeout);
        closeGatt();
        main.postDelayed(this::startConnection, 750);
    }

    private final Runnable timeout = this::timedOut;

    private void armTimeout(long delay) {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, delay);
    }

    private void timedOut() {
        if (!connected) {
            connectionFailed("Zeit abgelaufen");
        } else if (phase == Phase.OPEN) {
            fail("Bluetooth verbunden. Einrichtung des Adapters dauert zu lange.");
        } else {
            fail(phase == Phase.READ ? "Kein lesbarer Betriebsmodus." : "Keine Bestätigung empfangen.");
        }
    }

    void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        queue.clear();
        closeGatt();
        if (active == this) active = null;
    }

    private void closeGatt() {
        BluetoothGatt previous = gatt;
        gatt = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (SecurityException ignored) {
                // Android kann die Bluetooth-Berechtigung während der Verbindung entziehen.
            }
        }
    }

    private void finish(int mode, String error) {
        close();
        if (error == null) LauncherIcon.remember(context, mode);
        result.finish(mode, error, error == null && writeAttempted, error != null && writeAttempted,
                error == null || packetTrace.isEmpty() ? null : String.join("\n", packetTrace));
    }

    private void fail(String error) {
        String message = writeAttempted ? "Schaltzustand nicht bestätigt. " + error : error;
        finish(PhoenixMode.UNKNOWN, message + "\nDiagnose: " + connectionHistory + phase + " / " + operation + " / "
                + controlPackets + "/" + dataPackets + "/" + replies.rawMode + "/" + replies.modeError);
    }

    private void event(BluetoothGatt source, Runnable action) {
        main.post(() -> {
            if (closed || gatt != source) return;
            try {
                action.run();
            } catch (SecurityException | IllegalStateException ex) {
                fail("Bluetooth-Verbindung unterbrochen.");
            }
        });
    }

    @Override
    public void onConnectionStateChange(BluetoothGatt source, int status, int state) {
        event(source, () -> {
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                connectionFailed("Android-Code " + status + " (Zustand " + state + ")");
            } else if (state == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                operation = "Dienste";
                armTimeout(12000);
                if (!source.discoverServices()) fail("Bluetooth-Dienste konnten nicht gelesen werden.");
            }
        });
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt source, int status) {
        event(source, () -> {
            BluetoothGattService service = source.getService(SERVICE);
            if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                fail("Dieser Bluetooth-Adapter wird nicht unterstützt.");
                return;
            }

            control = service.getCharacteristic(CONTROL);
            command = service.getCharacteristic(COMMAND);
            bulk = service.getCharacteristic(BULK);
            if (control == null || command == null || control.getDescriptor(CCCD) == null) {
                fail("Dieser Bluetooth-Adapter wird nicht unterstützt.");
                return;
            }

            subscribe(control);
            subscribe(command);
            subscribe(bulk);

            // Verbindungsaufbau aus dem öffentlich beschriebenen Versuch für den Phoenix 12/800.
            enqueueWrite(control, "fa80ff");
            enqueueWrite(control, "f980");
            enqueueWrite(control, "01");
            enqueueWrite(command, "01");
            enqueueWrite(command, "0300");
            // Auch dieser Adapterbefehl gehört in den Mitschnitten zum Verbindungsaufbau.
            enqueueWrite(command, "060082189342102703010303");
            advance();
        });
    }

    private static UUID uuid(int number) {
        return UUID.fromString("306b000" + number + "-b081-4037-83dc-e59fcc3cdfd0");
    }

    private void subscribe(BluetoothGattCharacteristic characteristic) {
        if (characteristic == null) return;
        BluetoothGattDescriptor descriptor = characteristic.getDescriptor(CCCD);
        if (descriptor == null) return;
        int flags = characteristic.getProperties();
        byte[] value;
        if ((flags & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        } else if ((flags & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
            value = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
        } else {
            return;
        }

        queue.add(() -> {
            operation = "Antworten aktivieren";
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                fail("Bluetooth-Antworten konnten nicht aktiviert werden.");
                return;
            }
            boolean started;
            if (Build.VERSION.SDK_INT >= 33) {
                started = gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS;
            } else {
                descriptor.setValue(value);
                started = gatt.writeDescriptor(descriptor);
            }
            if (!started) fail("Bluetooth-Antworten konnten nicht aktiviert werden.");
        });
    }

    private void enqueueWrite(BluetoothGattCharacteristic characteristic, String hex) {
        queue.add(() -> write(characteristic, PhoenixMode.bytes(hex)));
    }

    private void write(BluetoothGattCharacteristic characteristic, byte[] value) {
        operation = characteristic.getUuid().toString().substring(0, 8);
        recordPacket("TX", characteristic.getUuid(), value);
        int flags = characteristic.getProperties();
        int type = (flags & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeCharacteristic(characteristic, value, type) == BluetoothStatusCodes.SUCCESS;
        } else {
            characteristic.setWriteType(type);
            characteristic.setValue(value);
            started = gatt.writeCharacteristic(characteristic);
        }
        if (!started) fail("Bluetooth-Befehl konnte nicht gesendet werden.");
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor descriptor, int status) {
        event(source, () -> sent(status));
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt source, BluetoothGattCharacteristic characteristic, int status) {
        event(source, () -> sent(status));
    }

    private void sent(int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            fail("Bluetooth-Befehl abgelehnt (" + status + ").");
            return;
        }
        inFlight = false;
        advance();
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic) {
        byte[] value = characteristic.getValue();
        if (value != null) onCharacteristicChanged(source, characteristic, value);
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic, byte[] value) {
        UUID channel = characteristic.getUuid();
        event(source, () -> {
            recordPacket("RX", channel, value);
            int mode;
            if (CONTROL.equals(channel)) {
                controlPackets++;
                mode = PhoenixMode.read(value);
            } else if (COMMAND.equals(channel) || BULK.equals(channel)) {
                dataPackets++;
                mode = replies.append(value, COMMAND.equals(channel));
            } else {
                return;
            }

            if (mode != PhoenixMode.UNKNOWN && (phase == Phase.READ || phase == Phase.VERIFY)) {
                observed = mode;
                advance();
            }
        });
    }

    // Nur die letzten Pakete dieses Versuchs im Speicher halten.
    private void recordPacket(String direction, UUID channel, byte[] packet) {
        StringBuilder line = new StringBuilder(direction).append(' ')
                .append(channel.toString(), 7, 8).append(' ');
        int length = Math.min(packet.length, 64);
        for (int i = 0; i < length; i++) {
            int value = packet[i] & 0xff;
            line.append(Character.forDigit(value >> 4, 16)).append(Character.forDigit(value & 15, 16));
        }
        if (packet.length > length) line.append(" ... (").append(packet.length).append(" Bytes)");

        if (packetTrace.size() == 48) packetTrace.remove();
        packetTrace.add(line.toString());
    }

    // Nur einen Bluetooth-Auftrag gleichzeitig senden. Den Schaltbefehl nie wiederholen.
    private void advance() {
        if (inFlight) return;
        Runnable operation = queue.poll();
        if (operation != null) {
            inFlight = true;
            operation.run();
            return;
        }

        if (phase == Phase.OPEN) {
            phase = Phase.READ;
            armTimeout(8000);
            requestMode(Phase.READ);
        } else if (phase == Phase.READ && observed != PhoenixMode.UNKNOWN) {
            if (requestedMode == PhoenixMode.UNKNOWN || requestedMode == observed) {
                finish(observed, null);
                return;
            }
            target = requestedMode == TOGGLE ? PhoenixMode.opposite(observed) : requestedMode;
            phase = Phase.WRITE;
            inFlight = true;
            writeAttempted = true;
            write(command, PhoenixMode.write(target));
        } else if (phase == Phase.WRITE) {
            observed = PhoenixMode.UNKNOWN;
            replies.reset();
            phase = Phase.VERIFY;
            armTimeout(8000);
            requestMode(Phase.VERIFY);
        } else if (phase == Phase.VERIFY && observed == target) {
            finish(observed, null);
        }
    }

    private void requestMode(Phase expected) {
        if (closed || phase != expected) return;
        if (!inFlight) {
            // Eine vollständige Anfrage auf 0003 senden. 0004 führt mehrteilige Nachrichten fort.
            enqueueWrite(command, PhoenixMode.READ_COMMAND);
            enqueueWrite(control, "f941");
            advance();
        }
        if (!closed) main.postDelayed(() -> {
            try {
                requestMode(expected);
            } catch (SecurityException | IllegalStateException ex) {
                fail("Bluetooth-Verbindung unterbrochen.");
            }
        }, 1200);
    }
}
