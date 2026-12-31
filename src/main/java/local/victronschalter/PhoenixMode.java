package local.victronschalter;

import java.util.Arrays;

final class PhoenixMode {
    static final int ON = 2;
    static final int OFF = 4;
    static final int ECO = 5;
    static final int UNKNOWN = -1;
    // Slot 03 des Inverters, ein Register als Liste mit einem Eintrag.
    static final String READ_COMMAND = "050381190200";

    private PhoenixMode() {}

    static byte[] bytes(String hex) {
        byte[] result = new byte[hex.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    // Register 0x0200: eingestellter Modus, unabhängig von Last und Ausgangsspannung.
    static int read(byte[] value) {
        // Nach dem Wert kann im selben Paket noch die Bestätigung folgen.
        if (value.length < 7 || value[0] != 8 || value[1] != 3 || value[2] != 0x19
                || value[3] != 2 || value[4] != 0 || value[5] != 0x41) {
            return UNKNOWN;
        }

        return normalize(value[6] & 0xff);
    }

    private static int normalize(int mode) {
        if (mode == 3) return ON;
        return mode == ON || mode == OFF || mode == ECO ? mode : UNKNOWN;
    }

    // Die Dateneingänge 0003 und 0004 liefern Teile desselben Antwortstroms.
    static final class Replies {
        private byte[] pending = new byte[0];
        int rawMode = UNKNOWN;
        int modeError = UNKNOWN;

        int append(byte[] packet, boolean lastChunk) {
            byte[] data = Arrays.copyOf(pending, pending.length + packet.length);
            System.arraycopy(packet, 0, data, pending.length, packet.length);
            int mode = UNKNOWN;
            int offset = 0;

            while (offset < data.length) {
                int available = data.length - offset;
                int kind = data[offset] & 0xff;
                if (kind != 8 && kind != 9) {
                    offset++;
                    continue;
                }
                if (available < 3) break;

                int addressType = data[offset + 2] & 0xff;
                if (addressType != 0x18 && addressType != 0x19 && kind == 8) {
                    offset++;
                    continue;
                }

                int header = addressType == 0x19 ? 5 : addressType == 0x18 ? 4 : 3;
                if (available <= header) break;
                boolean isMode = addressType == 0x19 && data[offset + 1] == 3
                        && data[offset + 3] == 2 && data[offset + 4] == 0;
                int marker = data[offset + header] & 0xff;
                if (kind == 9) {
                    if (isMode) modeError = marker;
                    offset += header + 1;
                    continue;
                }

                // Bytefolgen haben eine Längenangabe. Fremde Werte vollständig überspringen.
                int lengthBytes = 1;
                int payload;
                if (marker >= 0x40 && marker <= 0x57) {
                    payload = marker - 0x40;
                } else if (marker == 0x58) {
                    if (available <= header + 1) break;
                    lengthBytes = 2;
                    payload = data[offset + header + 1] & 0xff;
                } else {
                    offset++;
                    continue;
                }

                int length = header + lengthBytes + payload;
                if (available < length) break;
                if (isMode && payload == 1) {
                    rawMode = data[offset + header + lengthBytes] & 0xff;
                    mode = normalize(rawMode);
                }
                offset += length;
            }

            // Ein Paket auf 0003 beendet den Strom. Abgeschnittene Werte nicht weiterführen.
            pending = lastChunk ? new byte[0] : Arrays.copyOfRange(data, offset, data.length);
            return mode;
        }

        void reset() {
            pending = new byte[0];
            rawMode = UNKNOWN;
            modeError = UNKNOWN;
        }
    }

    static int opposite(int mode) {
        if (mode == OFF) return ON;
        if (mode == ON || mode == ECO) return OFF;
        throw new IllegalArgumentException("Unbekannter Modus");
    }

    static byte[] write(int mode) {
        if (mode != ON && mode != OFF) throw new IllegalArgumentException("Ungültiges Schaltziel");
        return bytes(mode == ON ? "0603821902004102" : "0603821902004104");
    }
}
