package local.victronschalter;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothDevice;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static local.victronschalter.VictronReadout.Source.BATTERY;
import static local.victronschalter.VictronReadout.Source.SOLAR;

final class SolarPanel implements SolarReadout.Listener {
    static final int NEARBY_PERMISSION = 4;
    private static final long DISCOVERY_WAIT = 12_000;
    private static final long RETRY_AFTER = 15_000;
    private static final long HISTORY_RETRY = 120_000;
    private static final long HISTORY_RETRY_AFTER_PROGRESS = 20_000;

    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final SolarReadout scan;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Slot solar = new Slot(SOLAR);
    private final Slot battery = new Slot(BATTERY);
    private final SolarMeasurements measurements = new SolarMeasurements();
    private final SolarDashboard dashboard;
    private SolarHistory history;
    private BluetoothDevice historyDevice;
    private SolarHistoryLink historyLink;
    private LocalDate historySyncedOn;
    private long historyRetryAt;
    private String historyStatus;
    private String historyDiagnostic;

    private boolean active;
    private long searchingSince;
    private long retryAt;
    private Slot permissionTarget;
    private Slot discoveryTarget;
    private AlertDialog dialog;
    private LinearLayout deviceList;
    private TextView discoveryMessage;
    private final Set<String> listed = new HashSet<>();
    private final Runnable tick = this::update;

    SolarPanel(MainActivity activity, LinearLayout parent) {
        this.activity = activity;
        prefs = MainActivity.appPreferences(activity);
        scan = new SolarReadout(activity);
        solar.restore(prefs);
        battery.restore(prefs);
        restoreHistory();

        dashboard = new SolarDashboard(activity, this::copyHistoryDiagnostic);
        parent.addView(dashboard, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        render();
    }

    View chargeView() {
        return dashboard.chargeView();
    }

    void resume() {
        active = true;
        searchingSince = SystemClock.elapsedRealtime();
        retryAt = 0;
        if (permissionTarget != null && hasPermission()) openAfterPermission();
        else update();
    }

    void pause() {
        active = false;
        handler.removeCallbacks(tick);
        scan.stop();
    }

    void stop() {
        // Der Android-Kopplungsdialog kann die sichtbare App kurz pausieren.
        cancelHistorySync();
    }

    void dismiss() {
        if (dialog != null) dialog.dismiss();
    }

    void configure(VictronReadout.Source source) {
        Slot slot = source == SOLAR ? solar : battery;
        if (hasPermission()) discover(slot);
        else {
            permissionTarget = slot;
            activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT}, NEARBY_PERMISSION);
        }
    }

    void permissionResult() {
        if (permissionTarget == null) return;
        if (!hasPermission()) {
            permissionTarget = null;
            new AlertDialog.Builder(activity).setTitle("Bluetooth-Zugriff fehlt")
                    .setMessage("Erlaube in den Android-Einstellungen den Zugriff auf Geräte in der Nähe.")
                    .setPositiveButton("OK", null).show();
        } else if (active) openAfterPermission();
    }

    private void openAfterPermission() {
        Slot slot = permissionTarget;
        permissionTarget = null;
        discover(slot);
    }

    private boolean hasPermission() {
        return activity.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void update() {
        handler.removeCallbacks(tick);
        boolean needed = solar.configured() || battery.configured() || discoveryTarget != null;
        long now = SystemClock.elapsedRealtime();
        if (!active || !needed || !hasPermission() || !scan.bluetoothEnabled()) {
            scan.stop();
        } else if (!scan.running() && now >= retryAt) {
            searchingSince = now;
            if (!scan.start(this)) retryAt = now + RETRY_AFTER;
        }
        if (active && needed) handler.postDelayed(tick, 2_000);
        if (discoveryMessage != null) {
            String status = !hasPermission() ? "Bluetooth-Zugriff fehlt."
                    : !scan.bluetoothEnabled() ? "Bitte Bluetooth einschalten."
                    : now < retryAt ? "Bluetooth-Suche pausiert. Neuer Versuch folgt."
                    : listed.isEmpty() && now - searchingSince >= DISCOVERY_WAIT
                            ? "Noch kein Gerät gefunden. Prüfe Instant Readout in VictronConnect."
                            : "Wähle dein Gerät aus. Instant Readout muss in VictronConnect aktiv sein.";
            discoveryMessage.setText(status);
        }
        syncHistory(now);
        render();
    }

    @Override
    public void scanFailed() {
        retryAt = SystemClock.elapsedRealtime() + RETRY_AFTER;
        update();
    }

    @Override
    public void received(SolarReadout.Packet packet) {
        Slot slot = SOLAR.matches(packet.data()) ? solar : BATTERY.matches(packet.data()) ? battery : null;
        if (slot == null) return;

        if (slot == discoveryTarget && listed.add(packet.address())) {
            String name = packet.name();
            if (name == null || name.trim().isEmpty()) name = slot.source.label;
            String displayName = name;
            addDevice(displayName + "\n" + packet.address(),
                    () -> enterKey(slot, packet.address(), displayName, packet.data()));
        }
        if (!packet.address().equals(slot.address)) return;

        slot.seen = SystemClock.elapsedRealtime();
        slot.wrongKey = !VictronReadout.keyHintMatches(packet.data(), slot.key);
        if (slot.wrongKey) measurements.clear(slot.source);
        else {
            VictronReadout.Reading reading = VictronReadout.read(slot.source, packet.data(), slot.key);
            measurements.accept(slot.source, reading, slot.seen);
            if (slot == solar && reading != null) {
                historyDevice = packet.device();
                Integer wh = reading.yieldHundredths() == null ? null : reading.yieldHundredths() * 10;
                if (history.record(LocalDate.now(), wh, reading.floatActive())) {
                    saveHistory();
                }
            }
        }
        render();
    }

    private void render() {
        long now = SystemClock.elapsedRealtime();
        boolean permitted = hasPermission();
        boolean enabled = permitted && scan.bluetoothEnabled();
        SolarMeasurements.Snapshot values = enabled ? measurements.snapshot(now) : null;
        Integer charge = values == null ? null : values.charge();
        Double delta = values == null ? null : values.batteryWatts();
        Integer production = values == null ? null : values.production();
        Integer yield = values == null ? null : values.yield();

        String batteryStatus = status(battery, now, permitted, enabled);
        String solarStatus = status(solar, now, permitted, enabled);
        dashboard.update(charge, batteryStatus, delta == null ? batteryStatus : signedWatts(delta), delta,
                production == null ? solarStatus : production + " W", production != null,
                yield == null ? solarStatus : String.format(Locale.GERMANY, "%.2f kWh", yield / 100.0), yield != null,
                values == null ? null : values.load());
        String syncStatus = historyLink == null ? historyStatus : "Lese Verlauf vom MPPT …";
        dashboard.updateHistory(history.window(LocalDate.now()), historyLink != null,
                syncStatus, historyDiagnostic != null);
    }

    private void restoreHistory() {
        cancelHistorySync();
        history = new SolarHistory(solar.configured() ? prefs.getString(historyKey(), "") : "");
        historyDevice = null;
        historySyncedOn = null;
        historyRetryAt = 0;
        historyStatus = null;
        historyDiagnostic = null;
    }

    private void syncHistory(long now) {
        if (!active) return;
        if (!solar.configured() || solar.wrongKey || !hasPermission() || !scan.bluetoothEnabled()) {
            cancelHistorySync();
            return;
        }
        if (historyLink != null || dialog != null || PhoenixLink.isBusy() || now < historyRetryAt
                || historyDevice == null || now - solar.seen >= SolarMeasurements.HOLD_FOR) return;

        LocalDate today = LocalDate.now();
        if (today.equals(historySyncedOn)) return;

        // Erst bei Empfang vom eingerichteten Regler verbinden und nur im Vordergrund lesen.
        var cached = history.completedOffsets(today);
        historyLink = new SolarHistoryLink(cached, reply -> {
            if (!today.equals(LocalDate.now())) return;

            LocalDate date = today.minusDays(reply.offset());
            boolean changed = reply.sample() != null
                    ? history.mergeDay(date, today, reply.sample(), reply.dailyRecord() && reply.offset() > 0)
                    : history.recordPeak(date, reply.peak());
            if (changed) {
                saveHistory();
                render();
            }
        }, (complete, diagnostic) -> {
            historyLink = null;
            if (today.equals(LocalDate.now())) {
                SolarHistory.Window window = history.window(today);
                boolean missingPeaks = window.days().stream().anyMatch(day -> day != null && day.maxWatts() == null);
                if (complete) {
                    historySyncedOn = today;
                    historyStatus = null;
                    historyDiagnostic = missingPeaks ? diagnostic : null;
                } else {
                    boolean pastDays = window.days().subList(0, SolarHistory.DAYS - 1).stream().anyMatch(day -> day != null);
                    historyStatus = pastDays ? "Verlauf teilweise geladen"
                            : "Verlauf per Bluetooth nicht abrufbar";
                    historyDiagnostic = diagnostic;
                    boolean progress = history.completedOffsets(today).size() > cached.size();
                    historyRetryAt = SystemClock.elapsedRealtime() + (progress ? HISTORY_RETRY_AFTER_PROGRESS : HISTORY_RETRY);
                }
            }
            render();
        });
        historyLink.open(activity, historyDevice);
    }

    private void copyHistoryDiagnostic() {
        if (historyDiagnostic == null) return;

        String diagnostic = activity.versionLabel() + " · MPPT-Verlauf · " + historyDiagnostic;
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("MPPT-Diagnose", diagnostic));
        Toast.makeText(activity, "MPPT-Diagnose kopiert", Toast.LENGTH_SHORT).show();
    }

    private void cancelHistorySync() {
        if (historyLink == null) return;
        historyLink.close();
        historyLink = null;
    }

    private String historyKey() {
        return "solar_history_" + solar.address;
    }

    private void saveHistory() {
        prefs.edit().putString(historyKey(), history.encode()).apply();
    }

    private String status(Slot slot, long now, boolean permitted, boolean enabled) {
        if (!slot.configured()) return "Nicht eingerichtet";
        if (!permitted) return "Bluetooth-Zugriff fehlt";
        if (!enabled) return "Bluetooth aus";
        if (slot.seen >= 0 && now - slot.seen < SolarMeasurements.HOLD_FOR) {
            return slot.wrongKey ? "Schlüssel prüfen" : "Kein Messwert";
        }
        if (slot.seen < 0 && now - searchingSince < SolarMeasurements.HOLD_FOR) return "Suche …";
        return "Nicht erreichbar";
    }

    private static String signedWatts(double value) {
        long watts = Math.round(value);
        return (watts > 0 ? "+" : "") + watts + " W";
    }

    private void discover(Slot slot) {
        dismiss();
        discoveryTarget = slot;
        searchingSince = SystemClock.elapsedRealtime();
        listed.clear();

        LinearLayout content = dialogContent();
        discoveryMessage = new TextView(activity);
        content.addView(discoveryMessage);
        deviceList = column();
        content.addView(deviceList);
        if (slot.configured()) addDevice("Schlüssel für " + slot.name + " ändern",
                () -> enterKey(slot, slot.address, slot.name, null));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(slot.source.label)
                .setView(scroll).setNegativeButton("Schließen", null);
        if (slot.configured()) builder.setNeutralButton("Gerät entfernen", (d, which) -> {
            slot.save(prefs, null, null, null);
            measurements.clear(slot.source);
            if (slot == solar) restoreHistory();
            update();
        });
        dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (dialog != d) return;
            dialog = null;
            discoveryTarget = null;
            deviceList = null;
            discoveryMessage = null;
            update();
        });
        dialog.show();
        update();
    }

    private void enterKey(Slot slot, String address, String name, byte[] packet) {
        // Den Suchdialog zuerst sauber abbauen, bevor der Eingabedialog ihn ersetzt.
        AlertDialog search = dialog;
        search.setOnDismissListener(null);
        dialog = null;
        discoveryTarget = null;
        deviceList = null;
        discoveryMessage = null;
        search.dismiss();

        LinearLayout content = dialogContent();
        TextView instructions = new TextView(activity);
        instructions.setText("Kopiere in VictronConnect den Schlüssel aus Produktinfo → Instant Readout → Details.");
        content.addView(instructions);
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setHint("Schlüssel mit 32 Zeichen");
        content.addView(input);

        AlertDialog entry = new AlertDialog.Builder(activity).setTitle(name).setView(content)
                .setNegativeButton("Zurück", (d, which) -> discover(slot)).setPositiveButton("Speichern", null).create();
        dialog = entry;
        entry.setOnDismissListener(d -> { if (dialog == d) dialog = null; });
        entry.show();
        entry.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String text = input.getText().toString();
            byte[] key = VictronReadout.parseKey(text);
            if (key == null) {
                input.setError("Der Schlüssel braucht 32 Zeichen (0–9 und A–F).");
            } else if (packet != null && !VictronReadout.keyHintMatches(packet, key)) {
                input.setError("Der Schlüssel passt nicht zu diesem Gerät.");
            } else {
                slot.save(prefs, address, name, text.replaceAll("\\s+", ""));
                measurements.clear(slot.source);
                if (slot == solar) restoreHistory();
                searchingSince = SystemClock.elapsedRealtime();
                entry.dismiss();
                update();
            }
        });
        update();
    }

    private void addDevice(String label, Runnable action) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        deviceList.addView(button);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout dialogContent() {
        LinearLayout content = column();
        int padding = activity.dp(24);
        content.setPadding(padding, activity.dp(8), padding, activity.dp(8));
        return content;
    }

    private static final class Slot {
        final VictronReadout.Source source;
        String address;
        String name;
        byte[] key;
        long seen = -1;
        boolean wrongKey;

        Slot(VictronReadout.Source source) {
            this.source = source;
        }

        void restore(SharedPreferences prefs) {
            address = prefs.getString(prefix() + "address", null);
            name = prefs.getString(prefix() + "name", source.label);
            key = VictronReadout.parseKey(prefs.getString(prefix() + "key", ""));
            seen = -1;
            wrongKey = false;
        }

        void save(SharedPreferences prefs, String address, String name, String key) {
            prefs.edit().putString(prefix() + "address", address).putString(prefix() + "name", name)
                    .putString(prefix() + "key", key).apply();
            restore(prefs);
        }

        private String prefix() {
            return "readout_" + source.name() + "_";
        }

        boolean configured() {
            return address != null && key != null;
        }
    }
}
