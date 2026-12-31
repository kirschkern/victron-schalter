package local.victronschalter;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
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
    private static final int MIN_MINUTES = 1;
    private static final int MAX_MINUTES = 1000;
    private static final int STEP_MINUTES = 5;
    private static final long TEN_MINUTES = 10 * 60_000L;
    private final MainActivity activity;
    private final Button toggle;
    private final ImageButton delete;
    private final LinearLayout editor;
    private final EditText minutes;
    private final TextView inputNotice;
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
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        toggle = button("Timer", this::toggleEditor);
        actions.addView(toggle, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        delete = new ImageButton(activity, null, android.R.attr.borderlessButtonStyle);
        delete.setImageResource(R.drawable.ic_delete);
        delete.setScaleType(ImageView.ScaleType.CENTER);
        delete.setPadding(0, 0, 0, 0);
        delete.setContentDescription("Timer löschen");
        delete.setVisibility(GONE);
        delete.setOnClickListener(view -> deleteTimer());
        actions.addView(delete, new LayoutParams(activity.dp(48), activity.dp(48)));
        addView(actions, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Freie Minuteneingabe; nur die Tasten ändern den Wert in Fünferschritten.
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

        // Der Hinweis steht unter den Tasten und verschwindet bei der nächsten Eingabe.
        inputNotice = new TextView(activity);
        inputNotice.setGravity(Gravity.CENTER);
        inputNotice.setTextColor(0xFFFFB4AB);
        inputNotice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        inputNotice.setVisibility(GONE);
        editor.addView(inputNotice);
        minutes.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                inputNotice.setVisibility(GONE);
            }

            @Override
            public void afterTextChanged(Editable text) {}
        });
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
        updateActions(at != 0);
        if (at == 0) {
            toggle.setText("Timer");
        } else if (!TimerSchedule.canSchedule(activity)) {
            toggle.setText("Alarmfreigabe fehlt");
        } else {
            showCountdown(at - System.currentTimeMillis());
        }
    }

    private void updateActions(boolean active) {
        int visibility = active ? VISIBLE : GONE;
        if (delete.getVisibility() == visibility) return;

        // Im Ruhezustand steht nur der kompakte Button rechts. Der Countdown nutzt den freien Platz.
        LayoutParams toggleLayout = (LayoutParams) toggle.getLayoutParams();
        toggleLayout.width = active ? 0 : LayoutParams.WRAP_CONTENT;
        toggleLayout.weight = active ? 1 : 0;
        toggle.setLayoutParams(toggleLayout);
        delete.setVisibility(visibility);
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
        int next = (validDuration(current) ? current : selectedMinutes) + increment;
        if (!validDuration(next)) return;

        minutes.setText(String.valueOf(next));
        minutes.setSelection(minutes.length());
    }

    private static boolean validDuration(int duration) {
        return duration >= MIN_MINUTES && duration <= MAX_MINUTES;
    }

    private void confirm() {
        int duration = enteredMinutes();
        if (!validDuration(duration)) {
            showInputNotice("Gib eine ganze Zahl von 1 bis 1000 ein.");
            return;
        }
        if (MainActivity.savedAdapter(activity) == null) {
            showInputNotice("Richte zuerst den Victron-Adapter ein.");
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

    private void showInputNotice(String message) {
        inputNotice.setText(message);
        inputNotice.setVisibility(VISIBLE);
    }
}
