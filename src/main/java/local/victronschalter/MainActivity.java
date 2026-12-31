package local.victronschalter;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@SuppressLint("MissingPermission")
public final class MainActivity extends Activity {
    private static final int PERMISSION = 1;
    private static final int BLUETOOTH_SETTINGS = 2;
    private static final String ADAPTER = "adapter";
    private static final String TOGGLE_ON_LAUNCH = "toggle_on_launch";

    private ImageButton power;
    private GradientDrawable powerSurface;
    private TextView modeLabel;
    private TextView message;
    private Button copyDiagnosis;
    private PhoenixLink link;
    private boolean pendingLaunch;
    private boolean pendingRead;
    private boolean resumed;
    private boolean refreshOnly;
    private AlertDialog chooser;
    private SwitchSettings settings;
    private AppUpdater updater;
    private SolarPanel solarPanel;
    private ShutdownControl shutdownControl;
    private String shownTimerResult;
    private final SharedPreferences.OnSharedPreferenceChangeListener timerResultListener = (prefs, key) -> {
        if (TimerSchedule.RESULT.equals(key)) showTimerResult();
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        updater = new AppUpdater(this);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(SolarDashboard.BACKGROUND);
        getWindow().setStatusBarColor(SolarDashboard.BACKGROUND);
        getWindow().setNavigationBarColor(SolarDashboard.BACKGROUND);

        // Titel und bestehende Symbole teilen sich die Kopfzeile (siehe docs/entscheidungen.md).
        FrameLayout actions = new FrameLayout(this);
        actions.setPadding(dp(8), dp(8), dp(8), 0);
        TextView title = new TextView(this);
        title.setText("Inverter");
        title.setTextColor(SolarDashboard.TEXT);
        title.setTextSize(27);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        actions.addView(title, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addHeaderButton(actions, Gravity.LEFT, R.drawable.ic_settings, "Einstellungen", () -> {
            settings = new SwitchSettings(this);
            settings.show();
        });
        addHeaderButton(actions, Gravity.RIGHT, R.drawable.ic_close, "App schließen", this::finish);
        screen.addView(actions, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(5), dp(20), dp(28));

        // Schalter und Ladestand teilen sich die obere Zeile (siehe docs/entscheidungen.md).
        int circleSize = dp(Math.max(1, Math.min(148, (getResources().getConfiguration().screenWidthDp - 52) / 2)));
        LinearLayout overview = new LinearLayout(this);
        overview.setGravity(Gravity.TOP);
        layout.addView(overview, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout switchColumn = new LinearLayout(this);
        switchColumn.setOrientation(LinearLayout.VERTICAL);
        switchColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams switchColumnLayout = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        switchColumnLayout.rightMargin = dp(12);
        overview.addView(switchColumn, switchColumnLayout);

        FrameLayout chargeColumn = new FrameLayout(this);
        overview.addView(chargeColumn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        // Der Farbverlauf wechselt mit dem bestätigten Inverter-Modus.
        power = new ImageButton(this);
        powerSurface = new GradientDrawable();
        powerSurface.setShape(GradientDrawable.OVAL);
        powerSurface.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        power.setBackground(powerSurface);
        power.setClipToOutline(true);
        power.setImageResource(R.drawable.ic_switch_mark);
        int iconInset = circleSize / 4;
        power.setPadding(iconInset, iconInset, iconInset, iconInset);
        power.setScaleType(ImageView.ScaleType.FIT_CENTER);
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            power.setForeground(getDrawable(ripple.resourceId));
        }
        power.setContentDescription("Inverter umschalten");
        power.setOnClickListener(view -> begin(!refreshOnly));
        power.setOnLongClickListener(view -> {
            if (link == null && ready()) chooseAdapter();
            return true;
        });
        switchColumn.addView(power, new LinearLayout.LayoutParams(circleSize, circleSize));

        modeLabel = new TextView(this);
        modeLabel.setTextColor(SolarDashboard.TEXT);
        modeLabel.setTextSize(20);
        modeLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        modeLabel.setIncludeFontPadding(false);
        modeLabel.setPadding(0, dp(9), 0, 0);
        modeLabel.setGravity(Gravity.CENTER);
        modeLabel.setImportantForAccessibility(TextView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        switchColumn.addView(modeLabel);

        shutdownControl = new ShutdownControl(this);
        layout.addView(shutdownControl, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setTextIsSelectable(true);
        message.setPadding(0, dp(8), 0, 0);
        message.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(message);

        copyDiagnosis = new Button(this, null, android.R.attr.borderlessButtonStyle);
        copyDiagnosis.setAllCaps(false);
        layout.addView(copyDiagnosis);

        solarPanel = new SolarPanel(this, layout);
        chargeColumn.addView(solarPanel.chargeView(), new FrameLayout.LayoutParams(
                circleSize, circleSize, Gravity.CENTER));
        // Auf kleinen Displays bleibt der Schalter erreichbar, wenn die Messwerte Platz brauchen.
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(layout);
        screen.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(screen);

        show(PhoenixMode.UNKNOWN, null, false);
        shownTimerResult = TimerSchedule.preferences(this).getString(TimerSchedule.RESULT, null);
        pendingLaunch = state == null && fromLauncher(getIntent());
        pendingRead = state == null && Intent.ACTION_VIEW.equals(getIntent().getAction());
        refreshOnly = !pendingLaunch;
    }

    private void addHeaderButton(FrameLayout bar, int side, int icon, String label, Runnable action) {
        ImageButton button = new ImageButton(this, null, android.R.attr.borderlessButtonStyle);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(label);
        button.setOnClickListener(view -> action.run());
        bar.addView(button, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL | side));
    }

    boolean toggleOnLaunch() {
        return appPreferences(this).getBoolean(TOGGLE_ON_LAUNCH, true);
    }

    void setToggleOnLaunch(boolean enabled) {
        appPreferences(this).edit().putBoolean(TOGGLE_ON_LAUNCH, enabled).apply();
    }

    void configureReadout(VictronReadout.Source source) {
        solarPanel.configure(source);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    String versionLabel() {
        try {
            return "Version " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ex) {
            return "Version unbekannt";
        }
    }

    void updateApp() {
        updater.check();
    }

    private static boolean fromLauncher(Intent intent) {
        return Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (fromLauncher(intent)) pendingLaunch = true;
        else if (Intent.ACTION_VIEW.equals(intent.getAction())) pendingRead = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        TimerSchedule.preferences(this).registerOnSharedPreferenceChangeListener(timerResultListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        LauncherIcon.refresh(this);
        TimerSchedule.ensureScheduled(this);
        shutdownControl.refresh();
        showTimerResult();
        if (pendingLaunch) {
            pendingLaunch = false;
            pendingRead = false;
            // Startverhalten beim Öffnen über das App-Symbol: siehe docs/entscheidungen.md.
            if (chooser == null) begin(toggleOnLaunch());
        } else if (pendingRead) {
            pendingRead = false;
            begin(false);
        }
        solarPanel.resume();
    }

    @Override
    protected void onPause() {
        resumed = false;
        solarPanel.pause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        solarPanel.stop();
        TimerSchedule.preferences(this).unregisterOnSharedPreferenceChangeListener(timerResultListener);
        if (link != null) {
            link.close();
            link = null;
            refreshOnly = true;
            show(PhoenixMode.UNKNOWN, null, false);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        updater.dismiss();
        solarPanel.dismiss();
        if (settings != null) settings.dismiss();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    private BluetoothAdapter bluetooth() {
        return getSystemService(BluetoothManager.class).getAdapter();
    }

    static SharedPreferences appPreferences(Context context) {
        // Die bisherigen Einstellungen unter demselben Namen lesen, unabhängig vom Starteintrag.
        return context.getSharedPreferences(MainActivity.class.getSimpleName(), MODE_PRIVATE);
    }

    static String savedAdapter(Context context) {
        return appPreferences(context).getString(ADAPTER, null);
    }

    private boolean ready() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, PERMISSION);
            return false;
        }
        if (bluetooth() == null || !bluetooth().isEnabled()) {
            show(PhoenixMode.UNKNOWN, "Bitte Bluetooth einschalten.", false);
            return false;
        }
        return true;
    }

    private void begin(boolean toggle) {
        if (!resumed || link != null) return;
        if (PhoenixLink.isBusy()) {
            show(PhoenixMode.UNKNOWN, "Der Timer verbindet sich gerade mit dem Inverter.", false);
            return;
        }
        show(PhoenixMode.UNKNOWN, null, false);
        if (!ready()) return;
        String address = savedAdapter(this);
        if (address == null) {
            chooseAdapter();
            return;
        }

        BluetoothDevice device = bluetooth().getBondedDevices().stream()
                .filter(candidate -> address.equals(candidate.getAddress()))
                .findFirst().orElse(null);
        if (device == null) {
            chooseAdapter();
            return;
        }
        connect(device, toggle, false);
    }

    private void chooseAdapter() {
        if (chooser != null) return;
        List<BluetoothDevice> devices = new ArrayList<>(bluetooth().getBondedDevices());
        devices.removeIf(device -> device.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC);
        devices.sort(Comparator.comparing(MainActivity::deviceLabel));
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Victron-Adapter auswählen")
                .setNegativeButton("Abbrechen", null)
                .setNeutralButton("Bluetooth-Einstellungen", (d, which) ->
                        startActivityForResult(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS), BLUETOOTH_SETTINGS));

        if (devices.isEmpty()) {
            dialog.setMessage("Kopple den VE.Direct Bluetooth Smart Dongle zuerst mit dem Handy.");
        } else {
            String[] labels = devices.stream().map(MainActivity::deviceLabel).toArray(String[]::new);
            dialog.setItems(labels, (d, which) -> connect(devices.get(which), false, true));
        }

        chooser = dialog.create();
        chooser.setOnDismissListener(d -> chooser = null);
        chooser.show();
    }

    private static String deviceLabel(BluetoothDevice device) {
        String name = device.getName();
        return (name == null || name.isBlank() ? "Bluetooth-Gerät" : name) + " (" + device.getAddress() + ")";
    }

    private void connect(BluetoothDevice device, boolean toggle, boolean setup) {
        if (PhoenixLink.isBusy()) {
            show(PhoenixMode.UNKNOWN, "Der Inverter ist gerade belegt. Bitte erneut versuchen.", false);
            return;
        }
        show(PhoenixMode.UNKNOWN, null, true);
        link = new PhoenixLink(toggle ? PhoenixLink.TOGGLE : PhoenixMode.UNKNOWN, (mode, error, changed, writeUnconfirmed, packetTrace) -> {
            link = null;
            if (setup && error == null) {
                appPreferences(this).edit().putString(ADAPTER, device.getAddress()).apply();
            }
            refreshOnly = writeUnconfirmed;
            show(mode, refreshOnly ? error + "\nTippe auf den Schalter, um den Modus zu prüfen." : error, false);
            if (packetTrace != null) showPacketTrace(error, packetTrace);
        });

        try {
            link.open(this, device);
        } catch (SecurityException | IllegalStateException ex) {
            link.close();
            link = null;
            show(PhoenixMode.UNKNOWN, "Bluetooth-Verbindung nicht möglich.", false);
        }
    }

    private void showTimerResult() {
        if (settings != null) settings.refresh();
        SharedPreferences prefs = TimerSchedule.preferences(this);
        String result = prefs.getString(TimerSchedule.RESULT, null);
        if (result == null || result.equals(shownTimerResult)) return;
        shownTimerResult = result;
        if (link != null) return;

        int mode = prefs.getInt(TimerSchedule.RESULT_MODE, PhoenixMode.UNKNOWN);
        if (mode != PhoenixMode.UNKNOWN) refreshOnly = false;
        else if (prefs.getBoolean(TimerSchedule.RESULT_UNCONFIRMED, false)) refreshOnly = true;
        show(mode, mode == PhoenixMode.UNKNOWN ? result : null, false);
    }

    private void showPacketTrace(String error, String packetTrace) {
        copyDiagnosis.setText("Diagnose kopieren");
        copyDiagnosis.setVisibility(Button.VISIBLE);
        copyDiagnosis.setOnClickListener(view -> {
            String detail = versionLabel() + "\n" + error + "\n" + packetTrace;
            getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("Inverter-Diagnose", detail));
            copyDiagnosis.setText("Diagnose kopiert");
        });
    }

    private void show(int mode, String detail, boolean busy) {
        boolean active = mode == PhoenixMode.ON || mode == PhoenixMode.ECO;
        powerSurface.setColors(active ? new int[]{0xFF4CA4DF, 0xFF7DC4BD} : new int[]{0xFF646464, 0xFF494949});
        power.setAlpha(mode == PhoenixMode.UNKNOWN ? 0.65f : 1f);
        String label = switch (mode) {
            case PhoenixMode.ON -> "An";
            case PhoenixMode.OFF -> "Aus";
            case PhoenixMode.ECO -> "ECO";
            default -> busy ? "Verbindung läuft" : "Modus unbekannt";
        };
        power.setStateDescription(label);
        modeLabel.setText(label);
        power.setEnabled(!busy);
        message.setText(detail);
        message.setVisibility(detail == null ? TextView.GONE : TextView.VISIBLE);
        copyDiagnosis.setVisibility(Button.GONE);
        copyDiagnosis.setOnClickListener(null);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == SwitchSettings.NOTIFICATIONS && settings != null) settings.refresh();
        if (request == SolarPanel.NEARBY_PERMISSION) solarPanel.permissionResult();
        if (request != PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            // Nach dem Systemdialog den Modus zunächst nur lesen.
            if (resumed) begin(false);
            else pendingRead = true;
        } else {
            show(PhoenixMode.UNKNOWN, "Erlaube den Zugriff auf Geräte in der Nähe.", false);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == BLUETOOTH_SETTINGS && ready()) chooseAdapter();
        if (request == AppUpdater.INSTALL_PERMISSION) updater.onInstallPermissionResult();
    }
}
