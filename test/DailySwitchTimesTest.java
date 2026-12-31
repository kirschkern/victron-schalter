package local.victronschalter;

import java.time.Instant;
import java.time.ZoneId;

public final class DailySwitchTimesTest {
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    public static void main(String[] args) {
        // Nur Ausschalten: Der nächste Lauf liegt am Folgetag und bleibt ein Ausschalttermin.
        check(DailySwitchTimes.next(-1, 23 * 60, Instant.parse("2026-11-10T22:01:00Z"), BERLIN),
                PhoenixMode.OFF, "2026-11-11T22:00:00Z");
        if (DailySwitchTimes.next(-1, -1, Instant.EPOCH, BERLIN) != null) {
            throw new AssertionError("Ohne Uhrzeit darf kein Alarm geplant werden.");
        }

        // Wird der Einschaltalarm bis nach der Ausschaltzeit verzögert, gilt der spätere Termin.
        check(DailySwitchTimes.latest(7 * 60, 23 * 60, Instant.parse("2026-11-10T22:02:00Z"), BERLIN),
                PhoenixMode.OFF, "2026-11-10T22:00:00Z");
        check(DailySwitchTimes.next(7 * 60, 23 * 60, Instant.parse("2026-11-10T22:02:00Z"), BERLIN),
                PhoenixMode.ON, "2026-11-11T06:00:00Z");

        // 02:30 fällt im März aus und wiederholt sich im Oktober. Der Auftrag läuft jeweils einmal.
        check(DailySwitchTimes.next(150, -1, Instant.parse("2026-03-29T00:59:00Z"), BERLIN),
                PhoenixMode.ON, "2026-03-29T01:30:00Z");
        check(DailySwitchTimes.next(-1, 150, Instant.parse("2026-10-25T00:30:00Z"), BERLIN),
                PhoenixMode.OFF, "2026-10-26T01:30:00Z");
        System.out.println("Terminberechnung bestanden.");
    }

    private static void check(DailySwitchTimes.Event event, int mode, String at) {
        if (event == null || event.mode() != mode || !event.at().equals(Instant.parse(at))) {
            throw new AssertionError("Erwartet: " + mode + " um " + at + ", erhalten: " + event);
        }
    }
}
