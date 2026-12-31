# Inverter-Schalter

## Windows

Die Windows-Testversion schaltet den Victron Phoenix 12/800 direkt per Bluetooth. Sie benötigt Windows 10 ab Version 2004 oder Windows 11, .NET Framework 4.8 und Bluetooth Low Energy.

1. Die mit `build-windows.ps1` erstellte EXE öffnen. Falls VictronConnect gerade mit dem Inverter verbunden ist, dort zuerst die Geräteansicht verlassen.
2. Unter dem Zahnrad **Victron suchen** klicken. Den Adapter des Inverters auswählen und **Verbinden** klicken. Für eine neue Kopplung kann die Bluetooth-PIN des Dongles in der App eingegeben werden.
3. Der runde Schalter wechselt zwischen **An** und **Aus**. Bei **ECO** schaltet er auf **Aus**. Die App fragt den Modus nach dem Schalten erneut ab.

Die Windows-Version liest beim Öffnen den aktuellen Modus des zuletzt verbundenen Inverters. Die Bluetooth-Verbindung und beide Schaltrichtungen müssen am echten Inverter geprüft werden.

Mit installiertem Windows SDK erzeugt `build-windows.ps1` die EXE unter `windows/output`.

## Android

Testversion für den Victron VE.Direct Inverter 12/800 230V mit VE.Direct Bluetooth Smart Dongle. Benötigt Android 12 oder neuer. Die App verbindet sich direkt über Bluetooth.

1. Den Inverter in VictronConnect einmal per Bluetooth verbinden und koppeln. Danach in VictronConnect die Geräteansicht verlassen, um die Verbindung zu trennen.
2. Die APK aus dem [aktuellen GitHub Release](https://github.com/kirschkern/victron-schalter/releases/latest) auf dem Handy öffnen und installieren.
3. Inverter-Schalter öffnen, den Zugriff auf Geräte in der Nähe erlauben und den gekoppelten Adapter des 12/800 auswählen. Die App liest bei der Einrichtung nur den Modus.
4. Beim Öffnen über das App-Symbol wird standardmäßig einmal umgeschaltet: An oder ECO wird Aus, Aus wird An. Unter **Einstellungen → Beim App-Start umschalten** lässt sich das abstellen. Dann zeigt die App beim Öffnen nur den aktuellen Modus. Der große Schalter schaltet in beiden Fällen manuell um. Langes Drücken öffnet die Adapterauswahl.

Für den ersten Versuch: in der App beide Richtungen testen, dann über das App-Symbol. Dabei jeweils am Gerät oder in VictronConnect prüfen, ob der Modus übernommen wurde. Vor dem erneuten Schalten VictronConnect wieder trennen. Die Anzeige ist der eingestellte Betriebsmodus. Sie misst nicht die Ausgangsspannung.

Das reguläre App-Symbol zeigt automatisch den zuletzt bestätigten Zustand nach Schalten, Timer oder Abfrage. ECO nutzt das An-Symbol. Bis zur ersten Bestätigung erscheint das neutrale Symbol. Der Startbildschirm entscheidet, ob das Symbol beim Wechsel an seiner bisherigen Position bleibt.

Unter **Einstellungen → Täglicher Timer** lassen sich Ein- und Ausschaltzeit getrennt speichern oder entfernen. Für die Nachtabschaltung reicht zum Beispiel **Ausschalten: 23:00 Uhr**. Morgens lässt sich der Inverter von Hand wieder einschalten. Android muss genaue Alarme erlauben. Der Timer kann bei gesperrtem Bildschirm laufen, wenn das Handy eingeschaltet ist und der gekoppelte Adapter per Bluetooth erreichbar ist. Nach einem Neustart muss das Handy einmal entsperrt werden. Nach **Stopp erzwingen** die App wieder öffnen.

Die Pushnachrichten werden lokal von Android angezeigt und lassen sich für beide Richtungen getrennt abschalten. Die App meldet bestätigte Änderungen oder fehlgeschlagene Versuche, sofern Android Benachrichtigungen erlaubt. Unter **Letzter Timerlauf** steht auch, wenn der gewünschte Modus bereits eingestellt war.

Mit **Einstellungen → Aktualisieren** sucht die App nach einer neueren APK. Beim ersten Update über die App gegebenenfalls in Android **Apps aus dieser Quelle zulassen** aktivieren. Das Update im Android-Dialog bestätigen.

Für **Solar & Batterie** in VictronConnect bei beiden Geräten unter **Produktinfo** die Sofortanzeige (**Instant Readout**) aktivieren. Dort in den Details steht der jeweilige Schlüssel. Im Inverter-Schalter unter **Einstellungen → Solar & Batterie** den MPPT 100/30 und den BMV-712 Smart auswählen und jeweils den passenden Schlüssel einfügen. Ein BlueSolar braucht dafür einen kompatiblen VE.Direct Bluetooth Smart Dongle. Die App liest die Werte per Bluetooth, solange sie geöffnet ist.

Der MPPT liefert Solarleistung und heutigen Ertrag. Der BMV liefert den Ladestand und die Batterieleistung: **+** lädt, **−** entlädt. Die App schätzt den Verbrauch aus der MPPT-Ausgangsleistung abzüglich der Batterieleistung. Die Schätzung gilt, wenn nur Solar lädt. Der BMV muss alle Verbraucher und Ladegeräte erfassen.

Das Diagramm zeigt die letzten 30 Tage einschließlich heute. Die App versucht beim Öffnen, den Verlauf des eingerichteten MPPT direkt über Bluetooth zu lesen. Dazu in VictronConnect die MPPT-Ansicht verlassen. Bei Bedarf unter dem Diagramm erneut aktualisieren. Schlägt der Abruf fehl, lässt sich dort die Diagnose kopieren. Fehlende Tage bleiben leer. Die Linie zeigt den Durchschnitt der vorhandenen Werte.

Der direkte Abruf stützt sich auf die [beobachteten Bluetooth-Leseanfragen für SmartSolar](https://github.com/vvvrrooomm/victron/blob/master/victron_smartsolar.py) und das [Victron-Format der Tagesregister](https://www.victronenergy.com/upload/documents/BlueSolar-HEX-protocol.pdf). Geräte und Firmware müssen im Bluetooth-Test geprüft werden.

Die Bluetooth-Befehle stützen sich auf [den veröffentlichten Versuch für den Phoenix 12/800](https://github.com/Olen/VictronConnect) und [die Analyse des Victron-Bluetooth-Protokolls](https://github.com/vvvrrooomm/victron). Victron dokumentiert das [Modusregister für VE.Direct](https://www.victronenergy.com/upload/documents/VE.Direct-HEX-Protocol-Phoenix-Inverter.pdf). Der Bluetooth-Ablauf muss am echten Gerät geprüft werden.

Zum Bauen das Projekt in Android Studio öffnen (SDK 35, Gradle 8.9 und JDK 17 oder neuer). Unter Windows baut `build-apk.ps1` mit einem JDK, der Datei `android.jar` von SDK 35 und Android Build Tools 35 auch ohne Gradle. Das Skript prüft die Modusauswertung, die Terminberechnung, die Solar- und Batteriewerte und die Signatur der APK.

Für ein Android-Release `versionCode` und `versionName` in `build.gradle` und `build-apk.ps1` erhöhen. Die signierte APK als `Inverter-Schalter-<versionCode>.apk` an das GitHub Release hängen, zum Beispiel `Inverter-Schalter-29.apk` für Version 0.29. Für Updates muss der lokale Signaturschlüssel derselbe bleiben. Den Schlüssel privat sichern.
