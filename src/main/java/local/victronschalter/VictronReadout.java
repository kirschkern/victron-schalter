package local.victronschalter;

import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class VictronReadout {
    static final int COMPANY = 0x02E1;
    static final int PRODUCT_ADVERTISEMENT = 0x10;
    private static final int PAYLOAD = 8;

    // Gleichstromleistung am MPPT-Ausgang oder direkt an der Batterie (mit Vorzeichen).
    record Reading(Integer yieldHundredths, Integer chargeTenths, Integer solarWatts, Double dcWatts,
                   boolean floatActive) {
        Reading(Integer yieldHundredths, Integer chargeTenths, Integer solarWatts, Double dcWatts) {
            this(yieldHundredths, chargeTenths, solarWatts, dcWatts, false);
        }
    }

    enum Source {
        SOLAR(1, 8, "MPPT-Laderegler"),
        BATTERY(2, 15, "BMV-712 Smart / SmartShunt");

        final int type;
        final int bytesNeeded;
        final String label;

        Source(int type, int bytesNeeded, String label) {
            this.type = type;
            this.bytesNeeded = bytesNeeded;
            this.label = label;
        }

        boolean matches(byte[] data) {
            return data != null && data.length >= PAYLOAD + bytesNeeded
                    && data[0] == PRODUCT_ADVERTISEMENT && data[4] == type;
        }
    }

    static byte[] parseKey(String text) {
        String hex = text.replaceAll("\\s+", "");
        if (!hex.matches("[0-9a-fA-F]{32}")) return null;

        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return key;
    }

    // Victron sendet als Schlüsselhinweis nur das erste Byte, keine vollständige Prüfung.
    static boolean keyHintMatches(byte[] data, byte[] key) {
        return data != null && data.length >= PAYLOAD && key != null && key.length == 16 && data[7] == key[0];
    }

    static Reading read(Source source, byte[] data, byte[] key) {
        if (!source.matches(data) || !keyHintMatches(data, key)) return null;

        // Die ersten zwei Bytes des AES-Zählers stehen vor den verschlüsselten Messwerten.
        byte[] counter = new byte[16];
        counter[0] = data[5];
        counter[1] = data[6];
        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(counter));
            byte[] payload = cipher.doFinal(data, PAYLOAD, Math.min(data.length - PAYLOAD, 16));
            return source == Source.SOLAR ? readSolar(payload) : readBattery(payload);
        } catch (GeneralSecurityException ex) {
            return null;
        }
    }

    private static Reading readSolar(byte[] payload) {
        int voltage = littleEndian16(payload, 2);
        int current = littleEndian16(payload, 4);
        int yield = littleEndian16(payload, 6);
        int watts = payload.length >= 10 ? littleEndian16(payload, 8) : 0xFFFF;
        Double outputWatts = voltage == 0x7FFF || current == 0x7FFF ? null
                : (short) voltage * (short) current / 1000.0;
        // Gerätezustand 5 ist Erhaltungsladung, siehe Victron VE.Direct-Protokoll.
        return new Reading(yield == 0xFFFF ? null : yield, null, watts == 0xFFFF ? null : watts, outputWatts, payload[0] == 5);
    }

    private static Reading readBattery(byte[] payload) {
        int voltage = littleEndian16(payload, 2);
        // Nach zwei Bits für den AUX-Eingang folgt der 22-Bit-Stromwert mit Vorzeichen.
        int current = (littleEndian16(payload, 8) | ((payload[10] & 0xFF) << 16)) >>> 2;
        int signedCurrent = (current << 10) >> 10;
        int charge = (littleEndian16(payload, 13) >>> 4) & 0x3FF;
        Double netWatts = voltage == 0x7FFF || current == 0x3FFFFF ? null
                : (short) voltage * (double) signedCurrent / 100_000;
        return new Reading(null, charge > 1000 ? null : charge, null, netWatts);
    }

    static Double estimatedLoad(Reading solar, Reading battery) {
        if (solar == null || battery == null || solar.dcWatts() == null || battery.dcWatts() == null) return null;

        // Bei weiteren Ladequellen lässt sich der Verbrauch so nicht zuverlässig bestimmen.
        double load = solar.dcWatts() - battery.dcWatts();
        return load < -2 ? null : Math.max(0, load);
    }

    private static int littleEndian16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }
}
