package local.victronschalter;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

final class SolarHistory {
    static final int DAYS = 30;
    // Negative Werte unterscheiden fehlende Daten von einem beobachteten Wechsel ohne Zeitanteil.
    static final int FLOAT_UNKNOWN = -1;
    static final int FLOAT_SEEN = -2;

    record Sample(int wh, int floatPermille, Integer maxWatts) {
        Sample(int wh, int floatPermille) {
            this(wh, floatPermille, null);
        }
    }
    record Day(int wh, boolean complete, int floatPermille, Integer maxWatts) {
        Day(int wh, boolean complete, int floatPermille) {
            this(wh, complete, floatPermille, null);
        }

        boolean reachedFloat() {
            return floatPermille > 0 || floatPermille == FLOAT_SEEN;
        }
    }
    record DatedYield(LocalDate date, int wh) {}
    record Window(LocalDate today, List<Day> days, int count, long totalWh,
                  DatedYield minYield, DatedYield maxYield, boolean partial) {
        double averageWh() {
            return count == 0 ? 0 : (double) totalWh / count;
        }
    }

    private final TreeMap<LocalDate, Day> days = new TreeMap<>();

    SolarHistory(String saved) {
        for (String row : saved.split(";")) {
            if (row.isEmpty()) continue;
            String[] fields = row.split(",");
            if (fields.length < 3 || fields.length > 5) continue;
            // Ältere Einträge können ohne Ladephase oder Tageshöchstleistung vorliegen.
            days.put(LocalDate.ofEpochDay(Long.parseLong(fields[0])),
                    new Day(Integer.parseInt(fields[1]), fields[2].equals("1"),
                            fields.length >= 4 ? Integer.parseInt(fields[3]) : FLOAT_UNKNOWN,
                            fields.length == 5 && !fields[4].equals("-") ? Integer.valueOf(fields[4]) : null));
        }
    }

    boolean record(LocalDate today, Integer wh, boolean floatActive) {
        Day current = days.get(today);
        if (wh == null && current == null) return false;

        int floatPermille = current == null ? FLOAT_UNKNOWN : current.floatPermille();
        if (floatActive && floatPermille <= 0) floatPermille = FLOAT_SEEN;
        Day updated = new Day(wh == null ? current.wh() : wh, false, floatPermille,
                current == null ? null : current.maxWatts());
        if (updated.equals(current)) return false;

        days.put(today, updated);
        prune(today);
        return true;
    }

    boolean mergeDay(LocalDate date, LocalDate today, Sample sample, boolean completeDay) {
        if (date.isBefore(today.minusDays(DAYS - 1)) || date.isAfter(today)) return false;

        Day current = days.get(date);
        if (!completeDay && current != null && current.complete()) return false;

        int wh = completeDay || current == null ? sample.wh() : Math.max(current.wh(), sample.wh());
        int floatPermille = sample.floatPermille();
        if (current != null && (floatPermille == FLOAT_UNKNOWN
                || (!completeDay && floatPermille == 0 && current.reachedFloat()))) {
            floatPermille = current.floatPermille();
        }
        Integer maxWatts = sample.maxWatts();
        if (current != null && current.maxWatts() != null) {
            if (maxWatts == null) maxWatts = current.maxWatts();
            else if (!completeDay) maxWatts = Math.max(current.maxWatts(), maxWatts);
        }
        Day updated = new Day(wh, completeDay, floatPermille, maxWatts);
        if (updated.equals(current)) return false;

        days.put(date, updated);
        prune(today);
        return true;
    }

    boolean recordPeak(LocalDate date, int watts) {
        Day current = days.get(date);
        if (current == null || (current.maxWatts() != null && current.maxWatts() >= watts)) return false;

        days.put(date, new Day(current.wh(), current.complete(), current.floatPermille(), watts));
        return true;
    }

    Set<Integer> completedOffsets(LocalDate today) {
        Set<Integer> offsets = new HashSet<>();
        for (int offset = 1; offset < DAYS; offset++) {
            Day day = days.get(today.minusDays(offset));
            if (day != null && day.complete() && day.maxWatts() != null
                    && day.floatPermille() != FLOAT_UNKNOWN) offsets.add(offset);
        }
        return offsets;
    }

    Window window(LocalDate today) {
        List<Day> values = new ArrayList<>(DAYS);
        long sum = 0;
        int count = 0;
        DatedYield minYield = null;
        DatedYield maxYield = null;
        boolean partial = false;
        for (int offset = DAYS - 1; offset >= 0; offset--) {
            LocalDate date = today.minusDays(offset);
            Day day = days.get(date);
            values.add(day);
            if (day == null) continue;

            sum += day.wh();
            count++;
            // Bei gleichem Ertrag zählt für die Datumsanzeige der jüngste Tag.
            if (minYield == null || day.wh() <= minYield.wh()) minYield = new DatedYield(date, day.wh());
            if (maxYield == null || day.wh() >= maxYield.wh()) maxYield = new DatedYield(date, day.wh());
            partial |= offset > 0 && !day.complete();
        }
        return new Window(today, Collections.unmodifiableList(values), count, sum, minYield, maxYield, partial);
    }

    String encode() {
        StringBuilder value = new StringBuilder();
        days.forEach((date, day) -> value.append(date.toEpochDay()).append(',').append(day.wh())
                .append(',').append(day.complete() ? '1' : '0').append(',').append(day.floatPermille())
                .append(',').append(day.maxWatts() == null ? "-" : day.maxWatts()).append(';'));
        return value.toString();
    }

    private void prune(LocalDate today) {
        days.headMap(today.minusDays(DAYS - 1), false).clear();
    }
}
