# Entscheidungen

- Die Windows-App soll den Inverter direkt vom PC aus ein- und ausschalten. Ihre Oberfläche orientiert sich an der mobilen App.

- Unter **Einstellungen** lässt sich wählen, ob der Inverter beim Öffnen über das App-Symbol umschaltet oder erst über den Schalter in der App. So lässt sich die App bei Bedarf öffnen, ohne den Modus zu ändern.
- Ein- und Ausschaltzeit sind getrennt und optional. Dadurch ist eine tägliche Nachtabschaltung mit manuellem Einschalten möglich. Der Timer arbeitet mit Stunde und Minute auch bei gesperrtem Handy. Benachrichtigungen für automatisches Ein- und Ausschalten sind getrennt einstellbar.
- Das reguläre App-Symbol zeigt automatisch den zuletzt bestätigten Inverter-Modus. Manuelles Schalten, der Timer und Abfragen aktualisieren es. So kommt die Anzeige ohne laufende Bluetooth-Abfragen oder Einrichten einer Verknüpfung aus.
- Oben links öffnet ein weißes Zahnrad die Einstellungen. Oben rechts schließt ein weißes X das App-Fenster. Beide Schaltflächen zeigen nur das Symbol.
- Die App zeigt den heutigen Solarertrag und die aktuelle Solarleistung vom MPPT 100/30 sowie den Ladestand vom BMV-712 Smart. Dessen Batterieleistung ist das Delta: positiv beim Laden, negativ beim Entladen. Der geschätzte Verbrauch und das Delta stehen getrennt in Watt.
- Auf der dunklen Startseite stehen der runde An/Aus-Schalter und der Ladestandring nebeneinander. Darunter folgen die Kacheln für Batterie-Delta, Solarleistung, Tagesertrag und Verbrauch.
- Unter der Ladestandsanzeige steht **Timer** rechts, solange keine einmalige Abschaltung geplant ist. Das Feld akzeptiert ganze Zahlen von 1 bis 1000 und zeigt **Min** hinter der Zahl. **+** und **−** ändern die Zahl um fünf, solange der neue Wert im Bereich liegt. **OK** startet die Abschaltung. **Abbrechen** verwirft die Bearbeitung. Der Mülleimer löscht die geplante Abschaltung.
- Der laufende Timer zeigt bei weniger als zehn Minuten auch Sekunden. Sobald die Zeit abgelaufen ist, steht **Wird abgeschaltet**. Nach der Abschaltung ist der Timer wieder inaktiv.
- Hinweise zur Timereingabe stehen unter **OK** und **Abbrechen**, damit beide Tasten sichtbar bleiben. Die nächste Eingabe blendet den Hinweis aus.
- Unter **Einstellungen → Aktualisieren** sucht die Android-App im öffentlichen Repo `kirschkern/victron-schalter` nach dem neuesten GitHub Release. Sie lädt eine neuere APK und öffnet den Android-Installationsdialog.
- Bei kurzen Bluetooth-Lücken zeigt die Startseite den letzten gültigen Messwert bis zu 30 Sekunden weiter. Neue gültige Messwerte ersetzen ihn sofort.
- Unten auf der Startseite stehen 30 Tage Solarertrag einschließlich heute als Balken. Eine Linie markiert den Durchschnitt. Der Hinweis zur Verbrauchsschätzung entfällt.
- Die App lädt den Solarverlauf automatisch per Bluetooth vom MPPT. CSV-Import, manuelle Bluetooth-Aktualisierung und die Meldung über einen erfolgreichen Abruf entfallen.
- Zwei Symbolbuttons wechseln zwischen Balken und Linie. Beide Diagramme sind gleich hoch. Die Linie zeigt alle 30 Tage auf einmal mit heute rechts. Ertragsbalken sind weiß, gemeldete Erhaltungsladung hat dieselbe Farbe wie der Ladestandring.
- Das Balkendiagramm scrollt horizontal mit heute links und älteren Tagen rechts. Es zeigt mindestens vier eckige Balken mit kleinem Abstand auf einmal. Über jedem Balken steht der Ertrag in Wh auf halbtransparentem dunklem Grund. Darunter stehen Datum und die höchste PV-Leistung des Tages als „max“ in W. Eine zusätzliche Zeile für heute entfällt.
- Beim Durchschnitt stehen der Gesamtertrag sowie der kleinste und größte Tagesertrag mit Datum. Alle Angaben beziehen sich auf das angezeigte Fenster von 30 Tagen.
