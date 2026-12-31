package local.victronschalter;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

final class ShutdownControl extends LinearLayout {
    private static final int STEP_MINUTES = 5;
    private final MainActivity activity;
    private final Button toggle;
    private final LinearLayout editor;
    private final EditText minutes;
    private final Runnable tick = this::refresh;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
        if (TimerSchedule.SHUTDOWN_AT.equals(key)) refresh();
    };

    ShutdownControl(MainActivity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(0, activity.dp(4), 0, activity.dp(8));

        toggle = button("Ausschalten in", () ->
                editorVisibility(editorIsOpen() ? GONE : VISIBLE));
        addView(toggle);

        // Direkte Eingabe und Auswahl in Fünferschritten.
        editor = new LinearLayout(activity);
        editor.setGravity(Gravity.CENTER);
        editor.setVisibility(GONE);
        Button less = button("−", () -> step(-STEP_MINUTES));
        less.setContentDescription("Fünf Minuten weniger");
        editor.addView(less);

        minutes = new EditText(activity);
        minutes.setSingleLine(true);
        minutes.setInputType(InputType.TYPE_CLASS_NUMBER);
        minutes.setGravity(Gravity.CENTER);
        minutes.setHint("Minuten");
        minutes.setText(String.valueOf(STEP_MINUTES));
        editor.addView(minutes, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

        Button more = button("+", () -> step(STEP_MINUTES));
        more.setContentDescription("Fünf Minuten mehr");
        editor.addView(more);
        editor.addView(button("OK", this::confirm));
        addView(editor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        TimerSchedule.preferences(activity).registerOnSharedPreferenceChangeListener(listener);
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        TimerSchedule.preferences(activity).unregisterOnSharedPreferenceChangeListener(listener);
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    void refresh() {
        removeCallbacks(tick);
        long at = TimerSchedule.shutdownAt(activity);
        if (at == 0) {
            toggle.setText("Ausschalten in");
        } else if (!TimerSchedule.canSchedule(activity)) {
            toggle.setText("Ausschalten in · Alarmfreigabe fehlt");
        } else {
            long remaining = at - System.currentTimeMillis();
            if (remaining <= 0) {
                toggle.setText("Abschaltung fällig");
            } else {
                toggle.setText("Ausschalten in " + ((remaining + 59_999) / 60_000) + " Min.");
                if (isAttachedToWindow()) postDelayed(tick, (remaining - 1) % 60_000 + 1);
            }
        }
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private boolean editorIsOpen() {
        return editor.getVisibility() == VISIBLE;
    }

    private void editorVisibility(int visibility) {
        if (visibility == GONE) {
            activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(minutes.getWindowToken(), 0);
            minutes.clearFocus();
        }
        editor.setVisibility(visibility);
    }

    private int enteredMinutes() {
        try {
            return Integer.parseInt(minutes.getText().toString());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private void step(int increment) {
        int current = enteredMinutes();
        long next = current - current % STEP_MINUTES + (long) increment;
        if (increment < 0 && current % STEP_MINUTES != 0) next += STEP_MINUTES;
        long maximum = Integer.MAX_VALUE - Integer.MAX_VALUE % STEP_MINUTES;
        minutes.setText(String.valueOf(Math.max(STEP_MINUTES, Math.min(next, maximum))));
        minutes.setSelection(minutes.length());
    }

    private void confirm() {
        int duration = enteredMinutes();
        if (duration < STEP_MINUTES || duration % STEP_MINUTES != 0) {
            minutes.setError("Gib 5, 10, 15 Minuten oder ein anderes Vielfaches von 5 ein.");
            return;
        }
        if (MainActivity.savedAdapter(activity) == null) {
            Toast.makeText(activity, "Richte zuerst den Victron-Adapter ein.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!TimerSchedule.scheduleShutdown(activity, duration)) {
            new AlertDialog.Builder(activity).setTitle("Genaue Alarme erlauben")
                    .setMessage("Erlaube genaue Alarme in Android und tippe danach erneut auf OK.")
                    .setNegativeButton("Abbrechen", null)
                    .setPositiveButton("Einstellungen", (dialog, which) -> activity.startActivity(
                            new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + activity.getPackageName()))))
                    .show();
            return;
        }
        editorVisibility(GONE);
    }
}
