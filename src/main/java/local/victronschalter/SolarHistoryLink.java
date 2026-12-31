package local.victronschalter;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

@SuppressLint("MissingPermission")
final class SolarHistoryLink extends BluetoothGattCallback {
    interface Result {
        void finished(boolean complete, String diagnostic);
    }

    private static final UUID SERVICE = uuid(1);
    private static final UUID CONTROL = uuid(2);
    private static final UUID COMMAND = uuid(3);
    private static final UUID BULK = uuid(4);
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final byte[] FLUSH = {(byte) 0xf9, 0x41};
    private static final byte[] KEEP_ALIVE = PhoenixMode.bytes("0600821893421027");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Result result;
    private final Consumer<SolarHistoryProtocol.Reply> received;
    private final int cachedDays;
    private final Queue<Runnable> operations = new ArrayDeque<>();
    private final SolarHistoryProtocol parser = new SolarHistoryProtocol();
    private final Map<Integer, SolarHistory.Sample> days = new TreeMap<>();
    private final Map<Integer, Integer> peaks = new TreeMap<>();
    private final Set<Integer> answered = new HashSet<>();
    private final Set<Integer> replyHeads = new HashSet<>();
    private final Set<String> packetKinds = new LinkedHashSet<>();
    private final Set<String> historyPacketKinds = new LinkedHashSet<>();
    private final Runnable timeout = () -> finish(this.phase, "Zeit abgelaufen");
    private final Runnable nextBlock = this::requestNextBlock;
    private final Runnable retryFlush = this::flushIfWaiting;
    private final Runnable mtuTimeout = this::finishMtuRequest;
    private final Queue<Integer> remaining = new ArrayDeque<>();
    private List<Integer> block = List.of();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic control;
    private BluetoothGattCharacteristic command;
    private BluetoothGattCharacteristic bulk;
    private boolean closed;
    private boolean waitingForWrite;
    private boolean waitingForMtu;
    private int mtu = 23;
    private String phase = "Verbindungsaufbau";
    private int commandPackets;
    private int bulkPackets;
    private int controlPackets;
    private boolean yesterdayProbeAnswered;
    private boolean probing;
    private boolean waitingForBlock;
    private int pass;
    private long lastSessionRefresh;
    private boolean wholeDayPacket;

    SolarHistoryLink(Set<Integer> cached, Consumer<SolarHistoryProtocol.Reply> received, Result result) {
        cachedDays = cached.size();
        answered.addAll(cached);
        this.received = received;
        this.result = result;
    }

    void open(Context context, BluetoothDevice device) {
        try {
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) finish(phase, "Android hat keine Verbindung gestartet");
            else main.postDelayed(timeout, 12_000);
        } catch (SecurityException | IllegalStateException ex) {
            finish(phase, "Bluetooth-Zugriff fehlgeschlagen");
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        operations.clear();
        BluetoothGatt previous = gatt;
        gatt = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (SecurityException ignored) {
                // Bluetooth-Zugriff kann während der Verbindung entfallen.
            }
        }
    }

    private void finish(String step, String reason) {
        if (closed) return;
        close();
        long knownPeaks = days.entrySet().stream()
                .filter(entry -> entry.getValue().maxWatts() != null && !peaks.containsKey(entry.getKey())).count() + peaks.size();
        String diagnostic = step + " · " + reason + " · " + days.size() + " gültige Tageswerte · "
                + answered.size() + " von " + SolarHistory.DAYS + " beantwortet · Paketanzahl Steuerung/Einzel/Mehrteilig "
                + controlPackets + "/" + commandPackets + "/" + bulkPackets
                + " · " + cachedDays + " Tage gespeichert · " + knownPeaks + " Maximalwerte empfangen · MTU " + mtu
                + " · Produktkennung " + (parser.productAnswered() ? "beantwortet" : "ohne Antwort")
                + " · Einzelanfrage gestern " + (yesterdayProbeAnswered ? "beantwortet" : "ohne Antwort");
        if (answered.size() < SolarHistory.DAYS) {
            List<Integer> missing = new ArrayList<>();
            List<Integer> started = new ArrayList<>();
            for (int day = 0; day < SolarHistory.DAYS; day++) {
                if (answered.contains(day)) continue;
                missing.add(day);
                if (replyHeads.contains(day)) started.add(day);
            }
            diagnostic += "\nOffene Tagesabstände: " + missing;
            diagnostic += " · davon mit Antwortkopf: " + started;
        }
        diagnostic += "\nTagesantworten verworfen: " + parser.rejectedDays() + " · unterbrochen: " + parser.interruptedDays();
        if (parser.lastDayError() != 0) diagnostic += " · Status Tagesregister 0x" + Integer.toHexString(parser.lastDayError());
        if (!packetKinds.isEmpty()) diagnostic += "\nPaketmerkmale: " + String.join(", ", packetKinds);
        diagnostic += "\nAntwortköpfe Verlauf: " + (historyPacketKinds.isEmpty() ? "keine" : String.join(", ", historyPacketKinds));
        result.finished(answered.size() == SolarHistory.DAYS, diagnostic);
    }

    private void event(BluetoothGatt source, Runnable action) {
        main.post(() -> {
            if (closed || gatt != source) return;
            try {
                action.run();
            } catch (IllegalStateException | SecurityException ex) {
                finish(phase, "Bluetooth-Zugriff fehlgeschlagen");
            }
        });
    }

    @Override
    public void onConnectionStateChange(BluetoothGatt source, int status, int state) {
        event(source, () -> {
            if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                finish(phase, "Verbindung beendet (Android " + status + ")");
            } else if (state == BluetoothProfile.STATE_CONNECTED) {
                phase = "Bluetooth-Dienste";
                if (!source.discoverServices()) finish(phase, "Suche konnte nicht starten");
            }
        });
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt source, int status) {
        event(source, () -> {
            BluetoothGattService service = source.getService(SERVICE);
            if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                finish(phase, service == null ? "Victron-Dienst fehlt (Android " + status + ")"
                        : "Suche fehlgeschlagen (Android " + status + ")");
                return;
            }

            control = service.getCharacteristic(CONTROL);
            command = service.getCharacteristic(COMMAND);
            bulk = service.getCharacteristic(BULK);
            if (control == null || command == null || bulk == null) {
                finish(phase, "Victron-Kanal fehlt");
                return;
            }

            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 60_000);
            operations.add(() -> {
                // 41 Bytes für einen Tageswert passen bei größerer MTU in eine Benachrichtigung.
                phase = "Bluetooth-Paketgröße";
                waitingForMtu = gatt.requestMtu(64);
                if (waitingForMtu) main.postDelayed(mtuTimeout, 1_500);
                else {
                    waitingForWrite = false;
                    next();
                }
            });
            subscribe(control);
            subscribe(command);
            subscribe(bulk);

            // Sitzungsaufbau aus SmartSolar-Mitschnitten. Danach nur GET für die Tagesregister.
            String setup = "Bluetooth-Sitzung";
            queueWrite(control, new byte[]{(byte) 0xfa, (byte) 0x80, (byte) 0xff}, setup);
            queueWrite(control, new byte[]{(byte) 0xf9, (byte) 0x80}, setup);
            queueWrite(command, new byte[]{1}, setup);
            queueWrite(command, new byte[]{3, 0}, setup);
            // Bluetooth-Sitzung im Adapter öffnen wie im SmartSolar-Mitschnitt und beim Inverter.
            queueWrite(command, PhoenixMode.bytes("060082189342102703010303"), "Victron-Sitzung öffnen");
            queueWrite(bulk, PhoenixMode.bytes("05008119ec0f05008119ec0e05008119010c0500"), setup);
            queueWrite(command, PhoenixMode.bytes("81189005008119ec3f05008119ec12"), setup);
            queueWrite(control, FLUSH, "Sitzungsantwort abrufen");
            operations.add(this::waitForPage);

            queueWrite(command, SolarHistoryProtocol.requestProductId(), "Produktkennung lesen");
            queueWrite(command, SolarHistoryProtocol.requestPeak(0), "Höchstleistung heute lesen");
            if (!answered.contains(1)) {
                queueWrite(command, SolarHistoryProtocol.requestYesterdayYield(), "Gestrigen Ertrag kurz abfragen");
                queueWrite(command, SolarHistoryProtocol.requestPeak(1), "Höchstleistung gestern lesen");
            }
            queueWrite(control, FLUSH, "Kurze Antworten abrufen");
            operations.add(() -> waitForReplies(250));
            operations.add(() -> {
                waitingForWrite = false;
                requestNextBlock();
            });
            next();
        });
    }

    @Override
    public void onMtuChanged(BluetoothGatt source, int value, int status) {
        event(source, () -> {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value;
            finishMtuRequest();
        });
    }

    private void finishMtuRequest() {
        if (!waitingForMtu) return;

        waitingForMtu = false;
        main.removeCallbacks(mtuTimeout);
        waitingForWrite = false;
        next();
    }

    private static UUID uuid(int number) {
        return UUID.fromString("306b000" + number + "-b081-4037-83dc-e59fcc3cdfd0");
    }

    private void subscribe(BluetoothGattCharacteristic channel) {
        operations.add(() -> {
            phase = "Antwortkanal " + channel.getUuid().toString().substring(4, 8);
            BluetoothGattDescriptor descriptor = channel.getDescriptor(CCCD);
            if (descriptor == null || !gatt.setCharacteristicNotification(channel, true)) {
                finish(phase, "Antworten konnten nicht aktiviert werden");
                return;
            }
            byte[] mode = (channel.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            if (Build.VERSION.SDK_INT >= 33) {
                int status = gatt.writeDescriptor(descriptor, mode);
                if (status != BluetoothStatusCodes.SUCCESS) finish(phase, "Android " + status);
            } else {
                descriptor.setValue(mode);
                if (!gatt.writeDescriptor(descriptor)) finish(phase, "Antworten konnten nicht aktiviert werden");
            }
        });
    }

    private void queueWrite(BluetoothGattCharacteristic channel, byte[] bytes, String step) {
        operations.add(() -> {
            phase = step;
            write(channel, bytes);
        });
    }

    private void waitForPage() {
        // Dem Regler zwischen den Anfragen Zeit für die mehrteiligen Antworten geben.
        waitForReplies(700);
    }

    private void waitForReplies(long milliseconds) {
        main.postDelayed(() -> {
            waitingForWrite = false;
            next();
        }, milliseconds);
    }

    private void requestNextBlock() {
        if (closed) return;
        if (waitingForWrite) {
            main.postDelayed(nextBlock, 50);
            return;
        }
        main.removeCallbacks(retryFlush);
        waitingForBlock = false;
        List<Integer> requested = new ArrayList<>();
        while (requested.isEmpty()) {
            if (remaining.isEmpty()) {
                if (pass == 2 || answered.size() == SolarHistory.DAYS) {
                    finish("Tageswerte", answered.size() == SolarHistory.DAYS ? "Abruf beendet" : "Einige Tage ohne Antwort");
                    return;
                }
                pass++;
                for (int day = 0; day < SolarHistory.DAYS; day++) if (!answered.contains(day)) remaining.add(day);
            }

            // Bei kurzen BLE-Paketen kann ein neuer Tageskopf den noch offenen Tageswert verdrängen.
            // Erst bündeln, wenn ein ganzer Datensatz tatsächlich in einem Paket angekommen ist.
            int limit = pass == 1 && wholeDayPacket ? 3 : 1;
            while (!remaining.isEmpty() && requested.size() < limit) {
                int day = remaining.remove();
                if (!answered.contains(day)) requested.add(day);
            }
        }
        block = requested;
        long now = SystemClock.elapsedRealtime();
        if (now - lastSessionRefresh >= 3_000) {
            lastSessionRefresh = now;
            queueWrite(command, KEEP_ALIVE, "Victron-Sitzung offen halten");
        }

        probing = pass == 1 && block.equals(List.of(1));
        for (SolarHistoryProtocol.RequestChunk part : SolarHistoryProtocol.requestChunks(block)) {
            queueWrite(part.last() ? command : bulk, part.bytes(), "Tagesanfragen " + block);
        }
        queueWrite(control, FLUSH, "Antworten abrufen");
        operations.add(() -> {
            waitingForWrite = false;
            waitingForBlock = true;
            phase = "Warte auf Tageswerte " + block;
            boolean done = answered.containsAll(block);
            main.postDelayed(nextBlock, done ? 35 : pass == 1 ? 650 : 950);
            if (!done) main.postDelayed(retryFlush, 260);
        });
        event(gatt, this::next);
    }

    private void flushIfWaiting() {
        if (!waitingForBlock || answered.containsAll(block)) return;

        operations.add(() -> write(control, FLUSH));
        next();
    }

    private void write(BluetoothGattCharacteristic channel, byte[] bytes) {
        int type = (channel.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        if (Build.VERSION.SDK_INT >= 33) {
            int status = gatt.writeCharacteristic(channel, bytes, type);
            if (status != BluetoothStatusCodes.SUCCESS) finish(phase, "Android " + status);
        } else {
            channel.setWriteType(type);
            channel.setValue(bytes);
            if (!gatt.writeCharacteristic(channel)) finish(phase, "Anfrage konnte nicht gesendet werden");
        }
    }

    private void next() {
        if (closed || waitingForWrite) return;
        Runnable operation = operations.poll();
        if (operation == null) return;
        waitingForWrite = true;
        operation.run();
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor descriptor, int status) {
        event(source, () -> completed(status));
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt source, BluetoothGattCharacteristic channel, int status) {
        event(source, () -> completed(status));
    }

    private void completed(int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            finish(phase, "Bluetooth-Auftrag abgelehnt (Android " + status + ")");
            return;
        }
        waitingForWrite = false;
        next();
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic channel) {
        byte[] value = channel.getValue();
        if (value != null) onCharacteristicChanged(source, channel, value.clone());
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic channel, byte[] value) {
        UUID id = channel.getUuid();
        boolean lastChunk = COMMAND.equals(id);
        boolean controlPacket = CONTROL.equals(id);
        if (!controlPacket && !lastChunk && !BULK.equals(id)) return;

        event(source, () -> {
            rememberPacketKind(id, value);
            if (controlPacket) {
                controlPackets++;
                return;
            }
            if (lastChunk) commandPackets++;
            else bulkPackets++;
            for (SolarHistoryProtocol.Reply reply : parser.accept(value, lastChunk)) {
                int offset = reply.offset();
                if (reply.dailyRecord()) {
                    answered.add(offset);
                    if (probing && offset == 1) yesterdayProbeAnswered = true;
                }

                if (reply.peak() != null) peaks.merge(offset, reply.peak(), Math::max);
                SolarHistory.Sample sample = reply.sample();
                if (sample != null && (reply.dailyRecord() || !answered.contains(offset))) {
                    if (sample.maxWatts() == null && peaks.containsKey(offset)) {
                        sample = new SolarHistory.Sample(sample.wh(), sample.floatPermille(), peaks.get(offset));
                    }
                    days.put(offset, sample);
                    received.accept(new SolarHistoryProtocol.Reply(offset, sample, reply.dailyRecord()));
                } else if (reply.peak() != null) {
                    received.accept(reply);
                }
            }
            if (answered.size() == SolarHistory.DAYS) finish("Tageswerte", "Abruf beendet");
            else if (waitingForBlock && answered.containsAll(block)) {
                waitingForBlock = false;
                main.removeCallbacks(retryFlush);
                main.removeCallbacks(nextBlock);
                main.postDelayed(nextBlock, 35);
            }
        });
    }

    private void rememberPacketKind(UUID channel, byte[] packet) {
        // Nur Kanal, Länge und erkennbare Registerköpfe. Keine Messwerte oder Zugangsdaten kopieren.
        String shape = channel.toString().substring(4, 8) + ":" + packet.length + " B";
        if (!CONTROL.equals(channel) && packet.length >= 5 && (packet[0] == 8 || packet[0] == 9)
                && packet[2] == 0x19) {
            shape += String.format(java.util.Locale.ROOT, " Typ %02x Register %02x%02x", packet[0], packet[3], packet[4]);
            int day = (packet[4] & 0xff) - 0x50;
            if (packet[3] == 0x10 && day >= 0 && day < SolarHistory.DAYS) {
                replyHeads.add(day);
                if (packet.length >= 7 && packet[0] == 8 && packet[5] == 0x58) {
                    shape += " Nutzlänge " + (packet[6] & 0xff);
                    if (packet.length >= 41 && packet[6] == 34) wholeDayPacket = true;
                }
            }
            if (packet[3] == 0x10 || (packet[3] == (byte) 0xed && (packet[4] & 0xff) >= 0xd0
                    && (packet[4] & 0xff) <= 0xd2)) {
                if (historyPacketKinds.size() < 8) historyPacketKinds.add(shape);
            }
        } else if (COMMAND.equals(channel) && packet.length >= 5 && packet[0] == 9
                && packet[2] == 0x18 && (packet[3] & 0xff) == 0x93) {
            shape += String.format(java.util.Locale.ROOT, " Sitzungsstatus %02x", packet[4]);
        }
        if (packetKinds.size() < 12) packetKinds.add(shape);
    }
}
