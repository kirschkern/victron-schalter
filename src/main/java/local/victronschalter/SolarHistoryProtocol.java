package local.victronschalter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class SolarHistoryProtocol {
    private static final int FIRST_DAY = 0x50;
    private static final int DAY_BYTES = 34;
    private byte[] pending = new byte[0];
    private boolean pendingFromSingleChannel;
    private boolean productAnswered;
    private int lastDayError;
    private int rejectedDays;
    private int interruptedDays;

    record Reply(int offset, SolarHistory.Sample sample, boolean dailyRecord, Integer peak) {
        Reply(int offset, SolarHistory.Sample sample, boolean dailyRecord) {
            this(offset, sample, dailyRecord, null);
        }
    }
    record RequestChunk(byte[] bytes, boolean last) {}

    static byte[] requestProductId() {
        // Produktkennung 0x0100 als kurze Leseprobe für dieselbe Sitzung.
        return new byte[]{5, 3, (byte) 0x81, 0x19, 1, 0};
    }

    static byte[] requestYesterdayYield() {
        // 0xEDD1 liefert den gestrigen Ertrag auch ohne den langen Tagesdatensatz.
        return new byte[]{5, 3, (byte) 0x81, 0x19, (byte) 0xed, (byte) 0xd1};
    }

    static byte[] requestPeak(int offset) {
        return new byte[]{5, 3, (byte) 0x81, 0x19, (byte) 0xed, (byte) (offset == 0 ? 0xd2 : 0xd0)};
    }

    boolean productAnswered() {
        return productAnswered;
    }

    int lastDayError() {
        return lastDayError;
    }

    int rejectedDays() {
        return rejectedDays;
    }

    int interruptedDays() {
        return interruptedDays;
    }

    static byte[] request(int offset) {
        if (offset < 0 || offset >= SolarHistory.DAYS) throw new IllegalArgumentException("Tagesabstand");
        // Bluetooth-GET für VE.Direct 0x1050 (heute) bis 0x106D (vor 29 Tagen).
        return new byte[]{5, 3, (byte) 0x81, 0x19, 0x10, (byte) (FIRST_DAY + offset)};
    }

    static List<RequestChunk> requestChunks(int start, int end) {
        List<Integer> days = new ArrayList<>();
        for (int day = start; day < end; day++) {
            days.add(day);
        }
        return requestChunks(days);
    }

    static List<RequestChunk> requestChunks(List<Integer> days) {
        byte[] batch = new byte[days.size() * 6];
        for (int i = 0; i < days.size(); i++) {
            byte[] request = request(days.get(i));
            System.arraycopy(request, 0, batch, i * request.length, request.length);
        }

        // Wie im SmartSolar-Mitschnitt: Fortsetzungen über 0004, Abschluss über 0003.
        List<RequestChunk> chunks = new ArrayList<>();
        for (int from = 0; from < batch.length; from += 20) {
            int to = Math.min(from + 20, batch.length);
            chunks.add(new RequestChunk(Arrays.copyOfRange(batch, from, to), to == batch.length));
        }
        return chunks;
    }

    List<Reply> accept(byte[] packet, boolean singleChannel) {
        boolean newDay = startsDayRecord(packet);
        boolean pendingDay = startsDayRecord(pending);
        boolean standalone = startsCompleteFrame(packet);
        // Ein neuer Tageskopf gehört nie zum vorherigen Datensatz, auch beim Kanalwechsel.
        if (newDay && pendingDay) interruptedDays++;
        boolean keepDay = singleChannel && standalone && !newDay && pendingDay;
        boolean restart = newDay || (singleChannel && pendingFromSingleChannel && standalone);
        int prefix = restart || keepDay ? 0 : pending.length;
        byte[] data = Arrays.copyOf(pending, prefix + packet.length);
        System.arraycopy(packet, 0, data, prefix, packet.length);

        List<Reply> replies = new ArrayList<>();
        int cursor = 0;
        while (cursor < data.length) {
            int kind = data[cursor] & 0xff;
            if ((kind != 8 && kind != 9) || (data.length > cursor + 1 && (data[cursor + 1] & 0xff) > 3)) {
                cursor++;
                continue;
            }
            if (data.length - cursor < 3) break;

            int addressType = data[cursor + 2] & 0xff;
            if (addressType != 0x18 && addressType != 0x19) {
                cursor++;
                continue;
            }
            int header = addressType == 0x19 ? 5 : 4;
            if (data.length - cursor <= header) break;

            int offset = (data[cursor + 4] & 0xff) - FIRST_DAY;
            boolean daily = addressType == 0x19 && data[cursor + 1] == 3 && data[cursor + 3] == 0x10
                    && offset >= 0 && offset < SolarHistory.DAYS;
            int marker = data[cursor + header] & 0xff;
            if (kind == 9) {
                // Status 0x04 kennzeichnet ein leeres Tagesregister. Andere Fehler bleiben offen.
                if (daily && marker == 0x04) replies.add(new Reply(offset, null, true));
                else if (daily && marker != 0) lastDayError = marker;
                cursor += header + 1;
                continue;
            }

            int payload = cursor + header + 1;
            int size;
            if (marker == 0x58) {
                if (data.length <= payload) break;
                size = data[payload++] & 0xff;
            } else if (marker >= 0x40 && marker <= 0x57) {
                size = marker - 0x40;
            } else {
                cursor++;
                continue;
            }
            if (data.length - payload < size) break;

            if (addressType == 0x19 && data[cursor + 1] == 3 && data[cursor + 3] == 1
                    && data[cursor + 4] == 0 && size == 2) productAnswered = true;
            if (daily && size == DAY_BYTES && data[payload] == 0 && data[payload + 13] == 0) {
                long units = unsigned(data, payload + 1, 4);
                if (units <= Integer.MAX_VALUE / 10) {
                    long peak = unsigned(data, payload + 24, 4);
                    Integer maxWatts = peak <= Integer.MAX_VALUE ? (int) peak : null;
                    replies.add(new Reply(offset, new SolarHistory.Sample((int) (units * 10), floatShare(data, payload), maxWatts), true));
                } else rejectedDays++;
            } else if (daily && size == 0) {
                replies.add(new Reply(offset, null, true));
            } else if (daily) {
                rejectedDays++;
            } else if (addressType == 0x19 && data[cursor + 1] == 3 && data[cursor + 3] == (byte) 0xed
                    && data[cursor + 4] == (byte) 0xd1 && (size == 2 || size == 4)) {
                long units = unsigned(data, payload, size);
                if (units != 0xffff && units <= Integer.MAX_VALUE / 10) {
                    replies.add(new Reply(1, new SolarHistory.Sample((int) (units * 10), SolarHistory.FLOAT_UNKNOWN), false));
                }
            } else if (addressType == 0x19 && data[cursor + 1] == 3 && data[cursor + 3] == (byte) 0xed
                    && size == 2 && (data[cursor + 4] == (byte) 0xd2 || data[cursor + 4] == (byte) 0xd0)) {
                int peak = (int) unsigned(data, payload, size);
                if (peak != 0xffff) replies.add(new Reply(data[cursor + 4] == (byte) 0xd2 ? 0 : 1, null, false, peak));
            }
            cursor = payload + size;
        }

        // Unvollständige Antworten auch bei 0003 für das nächste Paket behalten.
        if (!keepDay) {
            pending = Arrays.copyOfRange(data, cursor, data.length);
            pendingFromSingleChannel = singleChannel;
        }
        return replies;
    }

    private static boolean startsDayRecord(byte[] bytes) {
        if (bytes.length < 7 || bytes[0] != 8 || bytes[1] != 3 || bytes[2] != 0x19 || bytes[3] != 0x10) return false;
        int offset = (bytes[4] & 0xff) - FIRST_DAY;
        return offset >= 0 && offset < SolarHistory.DAYS && bytes[5] == 0x58 && bytes[6] == DAY_BYTES;
    }

    private static boolean startsCompleteFrame(byte[] bytes) {
        if (bytes.length < 5 || (bytes[0] != 8 && bytes[0] != 9) || (bytes[1] & 0xff) > 3) return false;
        int header = bytes[2] == 0x19 ? 5 : bytes[2] == 0x18 ? 4 : 0;
        if (header == 0 || bytes.length <= header) return false;
        if (bytes[0] == 9) return true;

        int marker = bytes[header] & 0xff;
        if (marker == 0x58) return bytes.length > header + 1 && bytes.length >= header + 2 + (bytes[header + 1] & 0xff);
        return marker >= 0x40 && marker <= 0x57 && bytes.length >= header + 1 + marker - 0x40;
    }

    private static int floatShare(byte[] data, int payload) {
        // Victron-Tagesregister: Minuten der drei Ladephasen. Der Anteil bezieht sich auf Zeit.
        int bulk = (int) unsigned(data, payload + 18, 2);
        int absorption = (int) unsigned(data, payload + 20, 2);
        int floating = (int) unsigned(data, payload + 22, 2);
        if (floating == 0xffff) return SolarHistory.FLOAT_UNKNOWN;
        if (floating == 0) return 0;
        if (bulk == 0xffff || absorption == 0xffff) return SolarHistory.FLOAT_SEEN;
        return Math.max(1, Math.round(1_000f * floating / (bulk + absorption + floating)));
    }

    private static long unsigned(byte[] bytes, int offset, int length) {
        long value = 0;
        for (int i = 0; i < length; i++) value |= (long) (bytes[offset + i] & 0xff) << (8 * i);
        return value;
    }
}
