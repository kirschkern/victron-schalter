package local.victronschalter;

public final class PhoenixModeTest {
    public static void main(String[] args) {
        check(PhoenixMode.opposite(read("08031902004102")) == PhoenixMode.OFF, "An -> Aus");
        check(PhoenixMode.opposite(read("08031902004104")) == PhoenixMode.ON, "Aus -> An");
        check(PhoenixMode.opposite(read("08031902004105")) == PhoenixMode.OFF, "ECO -> Aus");
        check(read("0803190200410409031001") == PhoenixMode.OFF, "Modus mit angehängter Bestätigung");
        check(read("08031902014102") == PhoenixMode.UNKNOWN, "Betriebszustand ist kein Modus");
        check(read("080319020041fd") == PhoenixMode.UNKNOWN, "Ruhezustand ist kein Aus-Modus");
        check(read("080319020041") == PhoenixMode.UNKNOWN, "Unvollständige Antwort");

        PhoenixMode.Replies replies = new PhoenixMode.Replies();
        check(replies.append(PhoenixMode.bytes("080319ed8d42160508031902"), false) == PhoenixMode.UNKNOWN,
                "Messwert mit Beginn der Modusantwort");
        check(replies.append(PhoenixMode.bytes("00410409031001"), true) == PhoenixMode.OFF,
                "Verteilter Modus mit Bestätigung");
        check(replies.append(PhoenixMode.bytes("08031901004708031902004102"), true) == PhoenixMode.UNKNOWN,
                "Eingebettete Bytefolge ist kein Modus");
        check(replies.append(PhoenixMode.bytes("090319020001"), true) == PhoenixMode.UNKNOWN
                && replies.modeError == 1, "Fehlerantwort ist kein Modus");
        check(replies.append(PhoenixMode.bytes("080319ed8d42"), true) == PhoenixMode.UNKNOWN,
                "Abgeschnittener Messwert am Ende der Nachricht");
        check(replies.append(PhoenixMode.bytes("08031902004102"), true) == PhoenixMode.ON,
                "Nächste Antwort beginnt unabhängig vom abgeschnittenen Messwert");

        try {
            PhoenixMode.opposite(PhoenixMode.UNKNOWN);
            throw new AssertionError("Bei unbekanntem Modus nicht schalten");
        } catch (IllegalArgumentException expected) {
            System.out.println("Modusprüfung bestanden.");
        }
    }

    private static int read(String hex) {
        return PhoenixMode.read(PhoenixMode.bytes(hex));
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
