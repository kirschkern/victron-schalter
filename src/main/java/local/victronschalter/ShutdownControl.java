package local.victronschalter;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

final class ShutdownControl extends LinearLayout {
    private static final int STEP_MINUTES = 5;
    private static final long TEN_MINUTES = 10 * 60_000L;
    private final MainActivity activity;
    private final Button toggle;
    private final ImageButton delete;
    private final LinearLayout editor;
    private final EditText minutes;
    private int selectedMinutes = STEP_MINUTES;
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

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER);
        toggle = button("Timer", this::toggleEditor);
        actions.addView(toggle, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        delete = new ImageButton(activity, null, android.R.attr.borderlessButtonStyle);
        delete.setImageResource(R.drawable.ic_delete);
        delete.setScaleType(ImageView.ScaleType.CENTER);
        delete.setPadding(0, 0, 0, 0);
        delete.setContentDescription("Timer löschen");
        delete.setVisibility(GONE);
        delete.setOnClickListener(view -> deleteTimer());
        actions.addView(delete, new LayoutParams(activity.dp(48), activity.dp(48)));
        addView(actions, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Direkte Eingabe und Auswahl in Fünferschritten.
        editor = new LinearLayout(activity);
        editor.setOrientation(VERTICAL);
        editor.setVisibility(GONE);
        LinearLayout input = new LinearLayout(activity);
        input.setGravity(Gravity.CENTER);
        Button less = button("−", () -> step(-STEP_MINUTES));
        less.setContentDescription("Fünf Minuten weniger");
        input.addView(less);

        minutes = new EditText(activity);
        minutes.setSingleLine(true);
        minutes.setInputType(InputType.TYPE_CLASS_NUMBER);
        minutes.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        minutes.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        minutes.setMinimumWidth(activity.dp(58));
        minutes.setId(generateViewId());
        input.addView(minutes);

        TextView unit = new TextView(activity);
        unit.setText("Min");
        unit.setLabelFor(minutes.getId());
        input.addView(unit);

        Button more = button("+", () -> step(STEP_MINUTES));
        more.setContentDescription("Fünf Minuten mehr");
        input.addView(more);
        editor.addView(input);

        LinearLayout confirmation = new LinearLayout(activity);
        confirmation.setGravity(Gravity.CENTER);
        confirmation.addView(button("Abbrechen", this::closeEditor));
        confirmation.addView(button("OK", this::confirm));
        editor.addView(confirmation);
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
        delete.setVisibility(at == 0 ? GONE : VISIBLE);
        if (at == 0) {
            toggle.setText("Timer");
        } else if (!TimerSchedule.canSchedule(activity)) {
            toggle.setText("Alarmfreigabe fehlt");
        } else {
            showCountdown(at - System.currentTimeMillis());
        }
    }

    private void showCountdown(long remaining) {
        if (remaining <= 0) {
            toggle.setText("Wird abgeschaltet");
            return;
        }

        boolean showSeconds = remaining < TEN_MINUTES;
        long interval = showSeconds ? 1000 : 60_000;
        long count = (remaining - 1) / interval + 1;
        String duration = showSeconds
                ? String.format(Locale.GERMANY, "%02d:%02d", count / 60, count % 60)
                : count + " Min.";
        toggle.setText("Ausschalten in " + duration);

        // Den Wechsel zur Sekundenanzeige auch genau an der Zehn-Minuten-Grenze einplanen.
        long delay = (remaining - 1) % interval + 1;
        if (!showSeconds) delay = Math.min(delay, remaining - TEN_MINUTES + 1);
        if (isAttachedToWindow()) postDelayed(tick, delay);
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void toggleEditor() {
        if (editor.getVisibility() == VISIBLE) {
            closeEditor();
            return;
        }

        minutes.setText(String.valueOf(selectedMinutes));
        minutes.setError(null);
        editor.setVisibility(VISIBLE);
    }

    private void closeEditor() {
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(minutes.getWindowToken(), 0);
        minutes.clearFocus();
        editor.setVisibility(GONE);
    }

    private void deleteTimer() {
        if (TimerSchedule.cancelShutdown(activity)) closeEditor();
        else Toast.makeText(activity, "Der Schaltvorgang läuft bereits.", Toast.LENGTH_SHORT).show();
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
        selectedMinutes = duration;
        closeEditor();
    }
}
