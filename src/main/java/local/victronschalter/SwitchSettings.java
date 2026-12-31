package local.victronschalter;

import android.Manifest;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

final class SwitchSettings {
    static final int NOTIFICATIONS = 3;
    private static final String ASKED_NOTIFICATIONS = "asked_timer_notifications";

    private final MainActivity activity;
    private final LinearLayout content;
    private final Button onTime;
    private final Button offTime;
    private final Button alarmAccess;
    private final Button notificationAccess;
    private final TextView result;
    private AlertDialog dialog;

    SwitchSettings(MainActivity activity) {
        this.activity = activity;
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8));

        Switch launch = addSwitch("Beim App-Start umschalten", activity.toggleOnLaunch());
        launch.setOnCheckedChangeListener((button, enabled) -> activity.setToggleOnLaunch(enabled));

        // Getrennte Schaltzeiten und Meldungen: siehe docs/entscheidungen.md.
        addHeading("Täglicher Timer");
        TextView description = new TextView(activity);
        description.setText("Ein- und Ausschaltzeit sind unabhängig. Das Handy braucht Bluetooth-Verbindung zum Inverter.");
        content.addView(description);
        onTime = addButton("", () -> pickTime(PhoenixMode.ON));
        offTime = addButton("", () -> pickTime(PhoenixMode.OFF));
        alarmAccess = addButton("Genaue Alarme erlauben", () -> activity.startActivity(
                new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + activity.getPackageName()))));

        addHeading("Benachrichtigungen zum Timer");
        addNotificationSwitch(PhoenixMode.ON, "Pushnachricht bei automatischer Aktivierung");
        addNotificationSwitch(PhoenixMode.OFF, "Pushnachricht bei automatischer Deaktivierung");
        notificationAccess = addButton("Benachrichtigungen erlauben", this::openNotificationAccess);
        result = new TextView(activity);
        result.setPadding(0, activity.dp(12), 0, 0);
        content.addView(result);

        addHeading("Solar & Batterie");
        for (VictronReadout.Source source : VictronReadout.Source.values()) {
            addButton(source.label, () -> activity.configureReadout(source));
        }

        TextView version = new TextView(activity);
        version.setTextAppearance(android.R.style.TextAppearance_Material_Caption);
        version.setText(activity.versionLabel());
        version.setPadding(0, activity.dp(12), 0, 0);
        content.addView(version);
        addButton("Aktualisieren", activity::updateApp);
    }

    void show() {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        refresh();
        dialog = new AlertDialog.Builder(activity).setTitle("Einstellungen").setView(scroll)
                .setPositiveButton("Fertig", null).show();
    }

    void dismiss() {
        if (dialog != null) dialog.dismiss();
    }

    void refresh() {
        int on = TimerSchedule.minute(activity, PhoenixMode.ON);
        int off = TimerSchedule.minute(activity, PhoenixMode.OFF);
        onTime.setText("Einschalten: " + formatTime(on));
        offTime.setText("Ausschalten: " + formatTime(off));
        alarmAccess.setVisibility((on >= 0 || off >= 0) && !TimerSchedule.canSchedule(activity) ? View.VISIBLE : View.GONE);
        boolean wantsNotifications = (on >= 0 && TimerSchedule.notifyFor(activity, PhoenixMode.ON))
                || (off >= 0 && TimerSchedule.notifyFor(activity, PhoenixMode.OFF));
        notificationAccess.setVisibility(wantsNotifications && !TimerService.notificationsEnabled(activity)
                ? View.VISIBLE : View.GONE);

        String lastResult = TimerSchedule.preferences(activity).getString(TimerSchedule.RESULT, null);
        result.setText(lastResult == null ? "" : "Letzter Timerlauf\n" + lastResult);
        result.setVisibility(lastResult == null ? View.GONE : View.VISIBLE);
    }

    private void pickTime(int mode) {
        int saved = TimerSchedule.minute(activity, mode);
        int initial = saved >= 0 ? saved : (mode == PhoenixMode.ON ? 7 : 23) * 60;
        int other = mode == PhoenixMode.ON ? PhoenixMode.OFF : PhoenixMode.ON;
        TimePickerDialog picker = new TimePickerDialog(activity, (view, hour, minute) -> {
            int time = hour * 60 + minute;
            if (time == TimerSchedule.minute(activity, other)) {
                Toast.makeText(activity, "Bitte unterschiedliche Uhrzeiten wählen.", Toast.LENGTH_LONG).show();
                return;
            }
            TimerSchedule.setMinute(activity, mode, time);
            refresh();
            if (TimerSchedule.notifyFor(activity, mode) && !askedForNotifications()) requestNotifications();
        }, initial / 60, initial % 60, true);
        picker.setTitle(mode == PhoenixMode.ON ? "Täglich einschalten" : "Täglich ausschalten");
        if (saved >= 0) picker.setButton(AlertDialog.BUTTON_NEUTRAL, "Zeit entfernen", (d, which) -> {
            TimerSchedule.setMinute(activity, mode, -1);
            refresh();
        });
        picker.show();
    }

    private void addNotificationSwitch(int mode, String label) {
        Switch toggle = addSwitch(label, TimerSchedule.notifyFor(activity, mode));
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            TimerSchedule.setNotifyFor(activity, mode, enabled);
            refresh();
            if (enabled && TimerSchedule.minute(activity, mode) >= 0 && !askedForNotifications()) requestNotifications();
        });
    }

    private boolean askedForNotifications() {
        return MainActivity.appPreferences(activity).getBoolean(ASKED_NOTIFICATIONS, false);
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;

        MainActivity.appPreferences(activity).edit().putBoolean(ASKED_NOTIFICATIONS, true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
    }

    private void openNotificationAccess() {
        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && (!askedForNotifications()
                || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            requestNotifications();
            return;
        }
        activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
    }

    private static String formatTime(int minute) {
        return minute < 0 ? "nicht eingestellt" : String.format(Locale.GERMANY, "%02d:%02d Uhr", minute / 60, minute % 60);
    }

    private void addHeading(String text) {
        TextView heading = new TextView(activity);
        heading.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0, activity.dp(16), 0, activity.dp(4));
        heading.setText(text);
        content.addView(heading);
    }

    private Switch addSwitch(String label, boolean checked) {
        Switch toggle = new Switch(activity);
        toggle.setText(label);
        toggle.setSwitchPadding(activity.dp(12));
        toggle.setMinHeight(activity.dp(48));
        toggle.setChecked(checked);
        content.addView(toggle);
        return toggle;
    }

    private Button addButton(String label, Runnable click) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(view -> click.run());
        content.addView(button);
        return button;
    }
}
