package local.victronschalter;

final class SolarMeasurements {
    // Anzeigepuffer für einzelne Messwerte, siehe docs/entscheidungen.md.
    static final long HOLD_FOR = 30_000;
    private static final long MAX_PAIR_GAP = 5_000;

    record Snapshot(Integer charge, Double batteryWatts, Integer production, Integer yield, Double load) {}

    private final Sample<Integer> charge = new Sample<>();
    private final Sample<Integer> production = new Sample<>();
    private final Sample<Integer> yield = new Sample<>();
    private final Sample<VictronReadout.Reading> solarPower = new Sample<>();
    private final Sample<VictronReadout.Reading> batteryPower = new Sample<>();
    private final Sample<Double> load = new Sample<>();

    void accept(VictronReadout.Source source, VictronReadout.Reading reading, long now) {
        if (reading == null) return;

        Sample<VictronReadout.Reading> power;
        if (source == VictronReadout.Source.SOLAR) {
            production.update(reading.solarWatts(), now);
            yield.update(reading.yieldHundredths(), now);
            power = solarPower;
        } else {
            charge.update(reading.chargeTenths(), now);
            power = batteryPower;
        }
        if (reading.dcWatts() == null) return;

        power.update(reading, now);
        updateLoad(now);
    }

    private void updateLoad(long now) {
        // Verbrauch nur aus zeitnahen Messungen berechnen. Ältere Paare laufen von selbst ab.
        VictronReadout.Reading solar = solarPower.current(now);
        VictronReadout.Reading battery = batteryPower.current(now);
        if (solar == null || battery == null || Math.abs(solarPower.measuredAt - batteryPower.measuredAt) > MAX_PAIR_GAP) return;

        Double estimate = VictronReadout.estimatedLoad(solar, battery);
        if (estimate == null) load.clear();
        else load.update(estimate, Math.min(solarPower.measuredAt, batteryPower.measuredAt));
    }

    Snapshot snapshot(long now) {
        VictronReadout.Reading battery = batteryPower.current(now);
        return new Snapshot(charge.current(now), battery == null ? null : battery.dcWatts(),
                production.current(now), yield.current(now), load.current(now));
    }

    void clear(VictronReadout.Source source) {
        if (source == VictronReadout.Source.SOLAR) {
            solarPower.clear();
            production.clear();
            yield.clear();
        } else {
            batteryPower.clear();
            charge.clear();
        }
        load.clear();
    }

    private static final class Sample<T> {
        private T value;
        private long measuredAt;

        void update(T next, long now) {
            if (next == null) return;
            value = next;
            measuredAt = now;
        }

        T current(long now) {
            return now - measuredAt < HOLD_FOR ? value : null;
        }

        void clear() {
            value = null;
        }
    }
}
