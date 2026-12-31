package local.victronschalter;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class SolarHistoryTest {
    public static void main(String[] args) {
        LocalDate today = LocalDate.of(2026, 11, 15);
        SolarHistory history = new SolarHistory("");
        history.record(today.minusDays(2), 600, false);
        history.record(today, 250, false);
        equal(true, history.record(today, 250, true));
        equal(false, history.record(today, 250, false));

        // Abgerufene Tageswerte in Wh, einschließlich einer echten Nullmessung.
        equal(false, history.mergeDay(today, today, sample(200, 0), false));
        equal(true, history.mergeDay(today.minusDays(1), today, sample(0, 0), true));
        equal(true, history.mergeDay(today.minusDays(2), today, new SolarHistory.Sample(1100, 500, 164), true));
        equal(true, history.mergeDay(today.minusDays(29), today, sample(650, 0), true));
        equal(false, history.mergeDay(today.minusDays(30), today, sample(900, 0), true));

        SolarHistory.Window window = new SolarHistory(history.encode()).window(today);
        equal(30, window.days().size());
        equal(4, window.count());
        equal(500.0, window.averageWh());
        equal(2000L, window.totalWh());
        equal(new SolarHistory.DatedYield(today.minusDays(1), 0), window.minYield());
        equal(new SolarHistory.DatedYield(today.minusDays(2), 1100), window.maxYield());
        equal(new SolarHistory.Day(650, true, 0), window.days().get(0));
        equal(new SolarHistory.Day(0, true, 0), window.days().get(28));
        equal(new SolarHistory.Day(250, false, SolarHistory.FLOAT_SEEN), window.days().get(29));
        equal(null, window.days().get(26));
        equal(false, window.partial());

        SolarHistory.Window tomorrow = history.window(today.plusDays(1));
        equal(3, tomorrow.count());
        equal(1350L, tomorrow.totalWh());
        equal(true, tomorrow.partial());
        equal(null, tomorrow.days().get(29));

        equal(false, history.mergeDay(today.minusDays(2), today, sample(90, 0), false));
        equal(new SolarHistory.Day(1100, true, 500, 164), history.window(today).days().get(27));
        equal(164, window.days().get(27).maxWatts());
        equal(Set.of(2), new SolarHistory(history.encode()).completedOffsets(today));
        equal(true, history.recordPeak(today, 109));
        equal(false, history.recordPeak(today, 99));
        equal(109, new SolarHistory(history.encode()).window(today).days().get(29).maxWatts());

        SolarHistory provisional = new SolarHistory("");
        LocalDate yesterday = today.minusDays(1);
        provisional.mergeDay(yesterday, today, sample(580, SolarHistory.FLOAT_UNKNOWN), false);
        provisional.recordPeak(yesterday, 146);
        equal(new SolarHistory.Day(580, false, SolarHistory.FLOAT_UNKNOWN, 146), provisional.window(today).days().get(28));
        equal(Set.of(), provisional.completedOffsets(today));
        provisional.mergeDay(yesterday, today, sample(550, 0), true);
        equal(new SolarHistory.Day(550, true, 0, 146), provisional.window(today).days().get(28));
        equal(Set.of(1), provisional.completedOffsets(today));

        provisional.record(today, 550, false);
        SolarHistory.DatedYield latest = new SolarHistory.DatedYield(today, 550);
        equal(latest, provisional.window(today).minYield());
        equal(latest, provisional.window(today).maxYield());
        equal(null, new SolarHistory("").window(today).minYield());

        SolarHistory old = new SolarHistory(today.toEpochDay() + ",250,0;");
        equal(new SolarHistory.Day(250, false, SolarHistory.FLOAT_UNKNOWN), old.window(today).days().get(29));

        checkBluetoothRead();
        System.out.println("Solarverlauf und Bluetooth-Auswertung geprüft.");
    }

    private static void checkBluetoothRead() {
        equal("050381190100", java.util.HexFormat.of().formatHex(SolarHistoryProtocol.requestProductId()));
        equal("050381191050", java.util.HexFormat.of().formatHex(SolarHistoryProtocol.request(0)));
        equal("05038119106d", java.util.HexFormat.of().formatHex(SolarHistoryProtocol.request(29)));
        equal("05038119edd2", java.util.HexFormat.of().formatHex(SolarHistoryProtocol.requestPeak(0)));
        equal("05038119edd0", java.util.HexFormat.of().formatHex(SolarHistoryProtocol.requestPeak(1)));

        // Drei Bluetooth-Stücke, die Registeranfragen dürfen an Stückgrenzen geteilt sein.
        List<SolarHistoryProtocol.RequestChunk> chunks = SolarHistoryProtocol.requestChunks(0, 10);
        equal(3, chunks.size());
        equal("0503811910500503811910510503811910520503", java.util.HexFormat.of().formatHex(chunks.get(0).bytes()));
        equal("8119105305038119105405038119105505038119", java.util.HexFormat.of().formatHex(chunks.get(1).bytes()));
        equal("1056050381191057050381191058050381191059", java.util.HexFormat.of().formatHex(chunks.get(2).bytes()));
        equal(List.of(false, false, true), chunks.stream().map(SolarHistoryProtocol.RequestChunk::last).toList());
        List<SolarHistoryProtocol.RequestChunk> retry = SolarHistoryProtocol.requestChunks(List.of(2, 19, 29));
        equal("05038119105205038119106305038119106d", java.util.HexFormat.of().formatHex(retry.get(0).bytes()));

        // Simulierte Registerantwort mit 0x0123 in 0,01 kWh, dann ein leerer Tag.
        byte[] header = PhoenixMode.bytes("080319105158220023010000");
        byte[] packet = Arrays.copyOf(header, 47);
        packet[25] = 20;
        packet[27] = 30;
        packet[29] = 50;
        packet[31] = 109;
        byte[] missing = PhoenixMode.bytes("090319105204");
        System.arraycopy(missing, 0, packet, 41, missing.length);
        SolarHistoryProtocol parser = new SolarHistoryProtocol();
        equal(List.of(), parser.accept(Arrays.copyOfRange(packet, 0, 20), false));
        equal(List.of(), parser.accept(Arrays.copyOfRange(packet, 20, 40), false));
        List<SolarHistoryProtocol.Reply> expected = List.of(new SolarHistoryProtocol.Reply(1,
                new SolarHistory.Sample(2910, 500, 109), true),
                new SolarHistoryProtocol.Reply(2, null, true));
        equal(expected, parser.accept(Arrays.copyOfRange(packet, 40, 47), true));

        // Geräte können auch alle Stücke über den Einzelkanal liefern.
        equal(List.of(), parser.accept(Arrays.copyOfRange(packet, 0, 20), true));
        // Ein eigenständiger aktueller Messwert darf die gerade empfangene Historie nicht abschneiden.
        equal(List.of(), parser.accept(PhoenixMode.bytes("080019ed8d428d0a"), true));
        equal(List.of(), parser.accept(Arrays.copyOfRange(packet, 20, 40), true));
        equal(expected, parser.accept(Arrays.copyOfRange(packet, 40, 47), true));

        // Der neue Tageskopf muss auch beim Kanalwechsel Vorrang vor einem unvollständigen älteren Tag haben.
        equal(List.of(), parser.accept(Arrays.copyOfRange(packet, 0, 20), false));
        byte[] otherDay = Arrays.copyOf(packet, packet.length);
        otherDay[4] = 0x53;
        otherDay[31] = (byte) 166;
        equal(List.of(), parser.accept(Arrays.copyOfRange(otherDay, 0, 20), true));
        equal(List.of(new SolarHistoryProtocol.Reply(0, null, false, 109)),
                parser.accept(PhoenixMode.bytes("080319edd2426d00"), true));
        equal(List.of(), parser.accept(Arrays.copyOfRange(otherDay, 20, 40), false));
        equal(List.of(new SolarHistoryProtocol.Reply(3, new SolarHistory.Sample(2910, 500, 166), true),
                        new SolarHistoryProtocol.Reply(2, null, true)),
                parser.accept(Arrays.copyOfRange(otherDay, 40, 47), true));
        equal(1, parser.interruptedDays());
        equal(List.of(new SolarHistoryProtocol.Reply(1, null, false, 146)),
                parser.accept(PhoenixMode.bytes("080319edd0429200"), true));
        equal(List.of(), parser.accept(PhoenixMode.bytes("080319edd042ffff"), true));

        byte[] zero = Arrays.copyOf(PhoenixMode.bytes("080319106D5822"), 41);
        equal(List.of(new SolarHistoryProtocol.Reply(29, new SolarHistory.Sample(0, 0, 0), true)), parser.accept(zero, true));
        byte[] invalid = Arrays.copyOf(zero, zero.length);
        invalid[20] = 1;
        equal(List.of(), parser.accept(invalid, true));
        equal(1, parser.rejectedDays());
        equal(List.of(), parser.accept(Arrays.copyOf(zero, 30), true));
        equal(List.of(), parser.accept(PhoenixMode.bytes("090319105201"), true));
        equal(1, parser.lastDayError());
        equal(List.of(), parser.accept(PhoenixMode.bytes("08031910304100"), true));
        equal(false, parser.productAnswered());
        equal(List.of(), parser.accept(PhoenixMode.bytes("08031901004256a0"), true));
        equal(true, parser.productAnswered());
        equal(List.of(new SolarHistoryProtocol.Reply(1, sample(1100, SolarHistory.FLOAT_UNKNOWN), false)),
                parser.accept(PhoenixMode.bytes("080319edd1426e00"), true));
    }

    private static SolarHistory.Sample sample(int wh, int floatPermille) {
        return new SolarHistory.Sample(wh, floatPermille);
    }

    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Erwartet " + expected + ", erhalten " + actual);
    }
}
