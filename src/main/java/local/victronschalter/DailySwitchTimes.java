package local.victronschalter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

final class DailySwitchTimes {
    record Event(int mode, int minute, Instant at) {}

    static Event next(int on, int off, Instant now, ZoneId zone) {
        Event start = occurrence(PhoenixMode.ON, on, now, zone, true);
        Event stop = occurrence(PhoenixMode.OFF, off, now, zone, true);
        return start != null && (stop == null || start.at().isBefore(stop.at())) ? start : stop;
    }

    static Event latest(int on, int off, Instant now, ZoneId zone) {
        Event start = occurrence(PhoenixMode.ON, on, now, zone, false);
        Event stop = occurrence(PhoenixMode.OFF, off, now, zone, false);
        return start != null && (stop == null || start.at().isAfter(stop.at())) ? start : stop;
    }

    // Bei der Zeitumstellung gilt die erste Uhrzeit; eine übersprungene Uhrzeit rückt nach vorne.
    private static Event occurrence(int mode, int minute, Instant now, ZoneId zone, boolean future) {
        if (minute < 0) return null;
        LocalDate date = now.atZone(zone).toLocalDate();
        LocalTime time = LocalTime.of(minute / 60, minute % 60);
        Instant at = date.atTime(time).atZone(zone).toInstant();
        if (future && !at.isAfter(now)) at = date.plusDays(1).atTime(time).atZone(zone).toInstant();
        if (!future && at.isAfter(now)) at = date.minusDays(1).atTime(time).atZone(zone).toInstant();
        return new Event(mode, minute, at);
    }
}
