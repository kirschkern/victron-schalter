package local.victronschalter;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;

@SuppressLint("MissingPermission")
public final class TimerService extends Service {
    private static final String WORK = "timer_work";
    private static final String RESULTS = "timer_results";
    private static final String MODE = "mode";
    private static final String MINUTE = "minute";
    private static final String SHUTDOWN = "shutdown";
    private static final int WORK_NOTIFICATION = 10;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Intent> pending = new ArrayDeque<>();
    private PhoenixLink link;
    private PowerManager.WakeLock awake;
    private int target;
    private int minute;
    private long shutdown;
    private long waitUntil;
    private boolean working;

    static Intent intent(Context context, DailySwitchTimes.Event event) {
        return new Intent(context, TimerService.class).putExtra(MODE, event.mode()).putExtra(MINUTE, event.minute());
    }

    static Intent shutdownIntent(Context context, long at) {
        return new Intent(context, TimerService.class).putExtra(MODE, PhoenixMode.OFF).putExtra(SHUTDOWN, at);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            pending.add(intent);
            if (!working) runNext();
        } else if (!working) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    // Ein naher täglicher Termin darf einen laufenden Bluetooth-Auftrag nicht abbrechen.
    private void runNext() {
        Intent intent = pending.poll();
        if (intent == null) {
            working = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }

        working = true;
        target = intent.getIntExtra(MODE, PhoenixMode.UNKNOWN);
        minute = intent.getIntExtra(MINUTE, -1);
        shutdown = intent.getLongExtra(SHUTDOWN, 0);
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(WORK, "Bluetooth-Verbindung des Timers", NotificationManager.IMPORTANCE_LOW));
            startForeground(WORK_NOTIFICATION, notification(this, WORK, "Inverter-Timer läuft", "Verbinde mit dem Inverter.").build(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (SecurityException | IllegalStateException ex) {
            complete(PhoenixMode.UNKNOWN, "Android hat den Bluetooth-Dienst blockiert.", false, false);
            return;
        }

        // Der Bildschirm bleibt aus. Die CPU bleibt nur für den begrenzten Bluetooth-Auftrag wach.
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "victronschalter:timer");
        awake.acquire(110_000);
        waitUntil = SystemClock.elapsedRealtime() + 50_000;
        connect();
    }

    private void connect() {
        boolean stillPlanned = shutdown > 0 ? TimerSchedule.shutdownAt(this) == shutdown
                : TimerSchedule.minute(this, target) == minute;
        if (!stillPlanned) {
            finishWork();
            return;
        }

        // Wenn die App gerade schaltet, wartet der Timer auf die Freigabe des Adapters.
        if (PhoenixLink.isBusy()) {
            if (SystemClock.elapsedRealtime() < waitUntil) handler.postDelayed(this::connect, 500);
            else complete(PhoenixMode.UNKNOWN, "Der Adapter ist belegt.", false, false);
            return;
        }

        try {
            BluetoothAdapter bluetooth = getSystemService(BluetoothManager.class).getAdapter();
            if (bluetooth == null || !bluetooth.isEnabled()) {
                complete(PhoenixMode.UNKNOWN, "Bluetooth ist aus.", false, false);
                return;
            }

            String address = MainActivity.savedAdapter(this);
            BluetoothDevice device = bluetooth.getBondedDevices().stream()
                    .filter(candidate -> candidate.getAddress().equals(address)).findFirst().orElse(null);
            if (device == null) {
                complete(PhoenixMode.UNKNOWN, "Kein gekoppelter Victron-Adapter eingerichtet.", false, false);
                return;
            }

            link = new PhoenixLink(target, (mode, error, changed, unconfirmed, trace) ->
                    complete(mode, error, changed, unconfirmed));
            link.open(this, device);
        } catch (SecurityException | IllegalStateException ex) {
            complete(PhoenixMode.UNKNOWN, "Bluetooth-Verbindung nicht möglich.", false, false);
        }
    }

    private void complete(int mode, String error, boolean changed, boolean unconfirmed) {
        report(this, target, mode, error, changed, unconfirmed);
        finishWork();
    }

    private void finishWork() {
        TimerSchedule.finishShutdown(this, shutdown);
        clearWork();
        runNext();
    }

    private void clearWork() {
        handler.removeCallbacksAndMessages(null);
        if (link != null) link.close();
        link = null;
        if (awake != null && awake.isHeld()) awake.release();
        awake = null;
    }

    @Override
    public void onDestroy() {
        clearWork();
        super.onDestroy();
    }

    static void report(Context context, int target, int mode, String error, boolean changed, boolean unconfirmed) {
        boolean on = target == PhoenixMode.ON;
        String title = on ? "Inverter automatisch eingeschaltet" : "Inverter automatisch ausgeschaltet";
        String detail = "Der Inverter hat den Modus bestätigt.";
        if (error != null) {
            title = on ? "Einschalten nicht bestätigt" : "Ausschalten nicht bestätigt";
            detail = error.split("\n", 2)[0];
        } else if (!changed) {
            title = on ? "Inverter war bereits an" : "Inverter war bereits aus";
        }

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM. HH:mm:ss"));
        TimerSchedule.preferences(context).edit().putInt(TimerSchedule.RESULT_MODE, mode)
                .putBoolean(TimerSchedule.RESULT_UNCONFIRMED, unconfirmed)
                .putString(TimerSchedule.RESULT, timestamp + " · " + title + "\n" + detail).apply();

        if ((!changed && error == null) || !TimerSchedule.notifyFor(context, target) || !notificationsEnabled(context)) return;

        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(RESULTS, "Inverter-Timer", NotificationManager.IMPORTANCE_DEFAULT));
        try {
            notifications.notify(target, notification(context, RESULTS, title, detail).setAutoCancel(true).build());
        } catch (SecurityException ignored) {
            // Das Ergebnis bleibt sichtbar, falls Android die Benachrichtigung inzwischen gesperrt hat.
        }
    }

    static boolean notificationsEnabled(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(RESULTS);
        return manager.areNotificationsEnabled() && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    private static Notification.Builder notification(Context context, String channel, String title, String detail) {
        // Der Benachrichtigungstipp öffnet die App zum Lesen, ohne den App-Start-Schalter auszulösen.
        PendingIntent open = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class).setAction(Intent.ACTION_VIEW), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_power)
                .setContentTitle(title).setContentText(detail).setContentIntent(open);
    }
}
