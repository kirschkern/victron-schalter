package local.victronschalter;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LauncherIcon extends BroadcastReceiver {
    private static final String NEUTRAL = "LauncherNeutral";
    private static final String ON = "LauncherOn";
    private static final String OFF = "LauncherOff";
    private static final String LAST_MODE = "last_confirmed_mode";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) refresh(context);
    }

    // Nur bestätigte Ergebnisse ändern das Symbol. Siehe docs/entscheidungen.md.
    static void remember(Context context, int mode) {
        if (mode == PhoenixMode.UNKNOWN) return;
        preferences(context).edit().putInt(LAST_MODE, mode).apply();
        refresh(context);
    }

    static void refresh(Context context) {
        String selected = switch (preferences(context).getInt(LAST_MODE, PhoenixMode.UNKNOWN)) {
            case PhoenixMode.ON, PhoenixMode.ECO -> ON;
            case PhoenixMode.OFF -> OFF;
            default -> NEUTRAL;
        };

        PackageManager manager = context.getPackageManager();
        Map<ComponentName, Integer> changes = new LinkedHashMap<>();
        try {
            addChange(context, manager, changes, selected, true);
            for (String alias : List.of(NEUTRAL, ON, OFF)) {
                if (!alias.equals(selected)) addChange(context, manager, changes, alias, false);
            }
            if (changes.isEmpty()) return;

            if (Build.VERSION.SDK_INT >= 33) {
                List<PackageManager.ComponentEnabledSetting> settings = new ArrayList<>();
                changes.forEach((component, state) -> settings.add(new PackageManager.ComponentEnabledSetting(
                        component, state, PackageManager.DONT_KILL_APP)));
                manager.setComponentEnabledSettings(settings);
            } else {
                // Unter Android 12 zuerst den neuen Starteintrag aktivieren, damit einer erreichbar bleibt.
                changes.forEach((component, state) ->
                        manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP));
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
            // Den bestätigten Modus behalten und beim nächsten Öffnen erneut anwenden.
        }
    }

    private static void addChange(Context context, PackageManager manager, Map<ComponentName, Integer> changes,
                                  String alias, boolean enabled) {
        ComponentName component = new ComponentName(context, context.getPackageName() + "." + alias);
        int current = manager.getComponentEnabledSetting(component);
        boolean currentlyEnabled = current == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                ? NEUTRAL.equals(alias) : current == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        if (currentlyEnabled != enabled) {
            changes.put(component, enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
        }
    }

    private static SharedPreferences preferences(Context context) {
        // Der Name bleibt erhalten, damit auch der bestätigte Zustand aus Version 0.10 übernommen wird.
        return context.getSharedPreferences("home_shortcut", Context.MODE_PRIVATE);
    }
}
