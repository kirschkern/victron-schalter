package local.victronschalter;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

import static local.victronschalter.VictronReadout.Source.BATTERY;
import static local.victronschalter.VictronReadout.Source.SOLAR;

public final class VictronReadoutTest {
    private static final byte[] KEY = VictronReadout.parseKey("00112233445566778899aabbccddeeff");

    public static void main(String[] args) {
        // Synthetische Victron-Pakete, mit einem getrennten AES-Werkzeug erzeugt.
        byte[] solarPacket = bytes("100276A0013B6F003FE7029B4709C43037947FA9");
        VictronReadout.Reading solar = VictronReadout.read(SOLAR, solarPacket, KEY);
        equal("Tagesertrag in 0,01 kWh", 123, solar.yieldHundredths());
        equal("Solarleistung", 210, solar.solarWatts());
        equal("MPPT-Ausgang (13,2 V × 15 A)", 198.0, solar.dcWatts());
        equal("Hauptladung ist keine Erhaltungsladung", false, solar.floatActive());

        VictronReadout.Reading floating = VictronReadout.read(SOLAR,
                bytes("100276A0013B6F0039E7029B4709C43037947FA9"), KEY);
        equal("Erhaltungsladung im Livepaket", true, floating.floatActive());

        VictronReadout.Reading charging = VictronReadout.read(BATTERY,
                bytes("10025CA30212AB00C5FF4FFC1E06B839D439D090CF91A62E"), KEY);
        equal("Ladestand in 0,1 %", 786, charging.chargeTenths());
        equal("Laden (12,8 V × 4,25 A)", 54.4, charging.dcWatts());
        equal("Verbrauch beim Laden", 144L, Math.round(VictronReadout.estimatedLoad(solar, charging)));

        VictronReadout.Reading discharging = VictronReadout.read(BATTERY,
                bytes("10025CA30224BA00608CFF26293408E3DF90B55AE1D03373"), KEY);
        equal("Entladen (12,8 V × −12,5 A)", -160.0, discharging.dcWatts());
        equal("Verbrauch bei Sonne und Entladen", 358.0, VictronReadout.estimatedLoad(solar, discharging));

        VictronReadout.Reading night = VictronReadout.read(SOLAR,
                bytes("100276A001416F003065E8E28D62384DDF1FFECC"), KEY);
        equal("Solarleistung nachts", 0, night.solarWatts());
        equal("Verbrauch nachts", 160.0, VictronReadout.estimatedLoad(night, discharging));
        equal("Laden ohne Sonne: Verbrauch unbekannt", null, VictronReadout.estimatedLoad(night, charging));

        VictronReadout.Reading noSolar = VictronReadout.read(SOLAR,
                bytes("100276A001476F00A7F1BFD9F9AA8DC5C1B545CD"), KEY);
        equal("Fehlende Solarwerte", new VictronReadout.Reading(null, null, null, null), noSolar);
        VictronReadout.Reading noBattery = VictronReadout.read(BATTERY,
                bytes("10025CA30235CA00A181F4415F6F4426DC76EF293A4DD095"), KEY);
        equal("Nicht synchronisierter BMV ohne Stromwert", new VictronReadout.Reading(null, null, null, null), noBattery);
        equal("Ohne Messwert kein Verbrauch", null, VictronReadout.estimatedLoad(solar, noBattery));

        equal("Kürzeres MPPT-Paket enthält weiterhin den Ertrag", 123,
                VictronReadout.read(SOLAR, Arrays.copyOf(solarPacket, 16), KEY).yieldHundredths());
        equal("Zu kurzes Paket", null, VictronReadout.read(SOLAR, Arrays.copyOf(solarPacket, 15), KEY));
        equal("Falscher Gerätetyp", null, VictronReadout.read(BATTERY, solarPacket, KEY));
        byte[] wrongKey = KEY.clone();
        wrongKey[0]++;
        equal("Abweichender Schlüsselhinweis", null, VictronReadout.read(SOLAR, solarPacket, wrongKey));
        equal("PIN ist kein Schlüssel", null, VictronReadout.parseKey("000000"));

        checkMeasurementBuffer(solar, charging, discharging, night);
    }

    private static void checkMeasurementBuffer(VictronReadout.Reading solar, VictronReadout.Reading charging,
                                               VictronReadout.Reading discharging, VictronReadout.Reading night) {
        SolarMeasurements measurements = new SolarMeasurements();
        measurements.accept(SOLAR, solar, 0);
        measurements.accept(BATTERY, charging, 1_000);
        measurements.accept(SOLAR, new VictronReadout.Reading(125, null, null, null), 15_000);
        measurements.accept(BATTERY, discharging, 28_000);

        SolarMeasurements.Snapshot beforeExpiry = measurements.snapshot(29_999);
        equal("Alter Solarwert bleibt kurz sichtbar", 210, beforeExpiry.production());
        equal("Neuer Tagesertrag ersetzt den alten sofort", 125, beforeExpiry.yield());
        equal("Neuer Batteriewert ersetzt den alten sofort", -160.0, beforeExpiry.batteryWatts());
        equal("Verbrauch bleibt bei ungleichen Messzeiten gepuffert", 144L, Math.round(beforeExpiry.load()));

        SolarMeasurements.Snapshot expired = measurements.snapshot(30_000);
        equal("Teilpaket verlängert den alten Solarwert nicht", null, expired.production());
        equal("Ein neuer Batteriewert verlängert den alten Verbrauch nicht", null, expired.load());
        equal("Tagesertrag hat einen eigenen Ablaufzeitpunkt", 125, expired.yield());

        measurements.accept(SOLAR, night, 30_000);
        SolarMeasurements.Snapshot restored = measurements.snapshot(30_000);
        equal("Null Watt ist ein gültiger Messwert", 0, restored.production());
        equal("Neues zeitnahes Paar liefert wieder den Verbrauch", 160.0, restored.load());

        measurements.clear(SOLAR);
        equal("Gerätewechsel verwirft Solarwert und Verbrauch", new SolarMeasurements.Snapshot(
                786, -160.0, null, null, null), measurements.snapshot(30_000));
    }

    private static byte[] bytes(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    private static void equal(String label, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(label + ": erwartet " + expected + ", erhalten " + actual);
        }
    }
}
