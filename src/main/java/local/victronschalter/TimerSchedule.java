package local.victronschalter;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import java.time.Instant;
import java.time.ZoneId;

public final class TimerSchedule extends BroadcastReceiver {
    private static final String ALARM = "local.victronschalter.TIMER_ALARM";
    private static final String PLANNED_AT = "planned_at";
    static final String SHUTDOWN_AT = "shutdown_at";
    static final String RESULT = "timer_result";
    static final String RESULT_MODE = "timer_result_mode";
    static final String RESULT_UNCONFIRMED = "timer_result_unconfirmed";
    private static boolean checkedFromApp;
    private static long runningShutdown;

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("switch_timer", Context.MODE_PRIVATE);
    }

    static int minute(Context context, int mode) {
        return preferences(context).getInt(mode == PhoenixMode.ON ? "on_minute" : "off_minute", -1);
    }

    static void setMinute(Context context, int mode, int minute) {
        preferences(context).edit().putInt(mode == PhoenixMode.ON ? "on_minute" : "off_minute", minute).apply();
        reschedule(context);
    }

    static boolean notifyFor(Context context, int mode) {
        return preferences(context).getBoolean(notificationKey(mode), true);
    }

    static void setNotifyFor(Context context, int mode, boolean enabled) {
        preferences(context).edit().putBoolean(notificationKey(mode), enabled).apply();
    }

    private static String notificationKey(int mode) {
        return mode == PhoenixMode.ON ? "notify_on" : "notify_off";
    }

    static boolean canSchedule(Context context) {
        return context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static long shutdownAt(Context context) {
        return preferences(context).getLong(SHUTDOWN_AT, 0);
    }

    static boolean scheduleShutdown(Context context, int minutes) {
        if (!canSchedule(context)) return false;
        long previous = shutdownAt(context);
        preferences(context).edit().putLong(SHUTDOWN_AT, System.currentTimeMillis() + minutes * 60_000L).apply();
        if (reschedule(context)) return true;

        SharedPreferences.Editor restore = preferences(context).edit();
        if (previous > 0) restore.putLong(SHUTDOWN_AT, previous);
        else restore.remove(SHUTDOWN_AT);
        restore.apply();
        reschedule(context);
        return false;
    }

    static boolean cancelShutdown(Context context) {
        long at = shutdownAt(context);
        if (at == 0) return true;
        if (at == runningShutdown) return false;

        SharedPreferences prefs = preferences(context);
        prefs.edit().remove(SHUTDOWN_AT).apply();
        // Ein früherer täglicher Termin behält seinen bereits geplanten Alarm.
        if (prefs.getLong(PLANNED_AT, -1) == at) reschedule(context);
        return true;
    }

    static void finishShutdown(Context context, long at) {
        if (at == 0) return;
        if (runningShutdown == at) runningShutdown = 0;
        if (shutdownAt(context) == at) preferences(context).edit().remove(SHUTDOWN_AT).apply();
    }

    private static Intent alarmIntent(Context context) {
        return new Intent(context, TimerSchedule.class).setAction(ALARM);
    }

    private static PendingIntent pendingAlarm(Context context) {
        return PendingIntent.getBroadcast(context, 0, alarmIntent(context),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
    }

    static void ensureScheduled(Context context) {
        PendingIntent operation = pendingAlarm(context);
        boolean firstCheck = !checkedFromApp;
        checkedFromApp = true;
        if (operation == null) {
            reschedule(context);
            return;
        }
        if (!firstCheck || !canSchedule(context)) return;

        // Ältere Android-Versionen können nach „Stopp erzwingen“ den Auftrag ohne Alarm behalten.
        long planned = preferences(context).getLong(PLANNED_AT, -1);
        long shutdown = shutdownAt(context);
        if (planned <= System.currentTimeMillis() || (shutdown > 0 && shutdown != runningShutdown && shutdown < planned)) {
            reschedule(context);
            return;
        }
        try {
            context.getSystemService(AlarmManager.class).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, planned, operation);
        } catch (SecurityException ignored) {
            // Die Freigabe kann zwischen Prüfung und Planung entzogen werden.
        }
    }

    // Ein Alarm für den nächsten Termin verhindert, dass zwei verspätete Alarme in falscher Reihenfolge schalten.
    private static boolean reschedule(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent previous = pendingAlarm(context);
        if (previous != null) {
            alarms.cancel(previous);
            previous.cancel();
        }

        Instant now = Instant.now();
        DailySwitchTimes.Event next = DailySwitchTimes.next(minute(context, PhoenixMode.ON),
                minute(context, PhoenixMode.OFF), now, ZoneId.systemDefault());
        long at = next == null ? Long.MAX_VALUE : next.at().toEpochMilli();
        long shutdown = shutdownAt(context);
        // Den laufenden Bluetooth-Auftrag bis zum Ergebnis nicht erneut einplanen.
        if (shutdown > 0 && shutdown != runningShutdown) at = Math.min(at, shutdown);
        SharedPreferences.Editor plan = preferences(context).edit();
        if (at == Long.MAX_VALUE || !alarms.canScheduleExactAlarms()) {
            plan.remove(PLANNED_AT).apply();
            return false;
        }

        PendingIntent operation = PendingIntent.getBroadcast(context, 0, alarmIntent(context).putExtra(PLANNED_AT, at),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation);
            plan.putLong(PLANNED_AT, at).apply();
            return true;
        } catch (SecurityException ex) {
            operation.cancel();
            plan.remove(PLANNED_AT).apply();
            return false;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ALARM.equals(intent.getAction())) {
            reschedule(context);
            return;
        }

        long planned = intent.getLongExtra(PLANNED_AT, -1);
        if (planned < 0 || planned != preferences(context).getLong(PLANNED_AT, -1)) return;

        Instant now = Instant.now();
        long shutdown = shutdownAt(context);
        DailySwitchTimes.Event due = DailySwitchTimes.latest(minute(context, PhoenixMode.ON),
                minute(context, PhoenixMode.OFF), now, ZoneId.systemDefault());
        // Wenn Android beide Termine zusammen ausliefert, hat die einmalige Abschaltung Vorrang.
        boolean once = runningShutdown == 0 && shutdown > 0 && shutdown <= now.toEpochMilli();
        if (once) runningShutdown = shutdown;
        reschedule(context);
        if (!once && (due == null || due.at().toEpochMilli() < planned)) return;

        int mode = once ? PhoenixMode.OFF : due.mode();
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            TimerService.report(context, mode, PhoenixMode.UNKNOWN, "Bluetooth-Zugriff fehlt.", false, false);
            if (once) finishShutdown(context, shutdown);
            return;
        }

        try {
            context.startForegroundService(once ? TimerService.shutdownIntent(context, shutdown)
                    : TimerService.intent(context, due));
        } catch (IllegalStateException | SecurityException ex) {
            TimerService.report(context, mode, PhoenixMode.UNKNOWN, "Android hat den Timer blockiert.", false, false);
            if (once) finishShutdown(context, shutdown);
        }
    }
}
