# Inverter-Schalter

Der Inverter-Schalter ist dafür gedacht, den **Victron Phoenix 12/800 VE.Direct** mit einem Klick ein- oder auszuschalten, sobald er in Bluetooth-Reichweite ist. So sparst du dir den langsamen Start von VictronConnect und die vielen Klicks bis zum Schalter.

Du kannst den Wechselrichter auch per Timer abschalten oder tägliche Schaltzeiten festlegen. Mit passenden Victron-Geräten zeigt die App den Batterieladestand, die aktuelle Solarleistung und den Solarertrag der letzten 30 Tage.

<img src="docs/screenshot-android.png" alt="Android-App mit Inverter-Schalter, Batterieladestand, Timer und Solarertrag" width="300">

## Auf Android installieren

Du brauchst **Android 12 oder neuer** und einen **VE.Direct Bluetooth Smart Dongle** am Wechselrichter.

1. Lade die APK aus dem [aktuellen GitHub Release](https://github.com/kirschkern/victron-schalter/releases/latest) aufs Handy. Öffne die Datei und bestätige die Installation. Falls Android nachfragt, erlaube die Installation aus der verwendeten Quelle.
2. Koppel den Dongle einmal in **VictronConnect**. Verlasse dort anschließend die Geräteansicht, damit der Inverter-Schalter sich verbinden kann.
3. Öffne **Inverter-Schalter**, erlaube den Zugriff auf Geräte in der Nähe und wähle den gekoppelten Dongle aus.

Beim Start über das App-Symbol schaltet die App den Inverter standardmäßig um. Das kannst du unter **Einstellungen → Beim App-Start umschalten** abstellen. Neue Versionen findest du unter **Einstellungen → Aktualisieren**.

## Timer und Messwerte

- **Timer** auf der Startseite plant eine einmalige Abschaltung. Den täglichen Timer findest du unter **Einstellungen → Täglicher Timer**. Erlaube dafür genaue Alarme in Android. Der Dongle muss zum Schaltzeitpunkt per Bluetooth erreichbar sein.
- Für **Solar & Batterie** aktiviere in VictronConnect unter **Produktinfo** die Sofortanzeige am MPPT 100/30 und BMV-712 Smart. Wähle beide Geräte in den App-Einstellungen aus und füge ihre Schlüssel für die Sofortanzeige ein.

<details>
<summary>Windows und eigene Builds</summary>

Die Windows-Testversion schaltet den Inverter per Bluetooth. Sie benötigt Windows 10 ab Version 2004 oder Windows 11 sowie .NET Framework 4.8. Mit installiertem Windows SDK erzeugt `build-windows.ps1` die EXE unter `windows/output`. Öffne dort die EXE und wähle unter dem Zahnrad **Victron suchen**.

Für Android brauchst du SDK 35 und JDK 17 oder neuer. Das Projekt lässt sich in Android Studio oder unter Windows mit `build-apk.ps1` bauen.

Für ein Android-Release `versionCode` und `versionName` in `build.gradle` und `build-apk.ps1` erhöhen. Die signierte APK als `Inverter-Schalter-<versionCode>.apk` an das GitHub Release hängen. Für Updates muss der lokale Signaturschlüssel derselbe bleiben. Den Schlüssel privat sichern.

Die Bluetooth-Umsetzung stützt sich auf [Olen/VictronConnect](https://github.com/Olen/VictronConnect), [vvvrrooomm/victron](https://github.com/vvvrrooomm/victron) und die VE.Direct-Protokolle von Victron für [Phoenix-Inverter](https://www.victronenergy.com/upload/documents/VE.Direct-HEX-Protocol-Phoenix-Inverter.pdf) und [Solarregler](https://www.victronenergy.com/upload/documents/BlueSolar-HEX-protocol.pdf).

</details>
