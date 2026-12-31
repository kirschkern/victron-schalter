package local.victronschalter;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.Objects;

final class SolarDashboard extends LinearLayout {
    static final int BACKGROUND = 0xFF303030;
    static final int TEXT = 0xFFF1F1F1;
    private static final int SECONDARY = 0xFFBDBDBD;
    private static final int TRACK = 0xFF444444;
    static final int RING = 0xFF6FC3C0;
    private static final int TILE = 0xFF3B3B3B;
    private static final int SOLAR = 0xFFFFC84B;
    private static final int CHARGING = 0xFF8EE0A8;
    private static final int DISCHARGING = 0xFFFFA298;

    private final MainActivity activity;
    private final ChargeRing charge;
    private final Metric delta;
    private final Metric production;
    private final Metric yield;
    private final Metric load;
    private final SolarHistoryCard history;

    SolarDashboard(MainActivity activity, Runnable copyDiagnostic) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);

        // Die Startseite platziert den Ladestand neben dem Schalter.
        charge = new ChargeRing();

        delta = new Metric("Batterie-Delta", R.drawable.ic_metric_delta, SECONDARY);
        production = new Metric("Solarleistung", R.drawable.ic_metric_sun, SOLAR);
        yield = new Metric("Solarertrag heute", R.drawable.ic_metric_yield, SOLAR);
        load = new Metric("Verbrauch", R.drawable.ic_metric_home, SECONDARY);
        addRow(delta, production, 0);
        addRow(yield, load, activity.dp(10));

        history = new SolarHistoryCard(activity, copyDiagnostic);
        LayoutParams historyLayout = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        historyLayout.topMargin = activity.dp(12);
        addView(history, historyLayout);
    }

    View chargeView() {
        return charge;
    }

    void updateHistory(SolarHistory.Window window, boolean updating, String status, boolean hasDiagnostic) {
        history.update(window, updating, status, hasDiagnostic);
    }

    void update(Integer chargeTenths, String chargeStatus, String deltaText, Double batteryWatts,
                String solarText, boolean hasSolar, String yieldText, boolean hasYield, Double loadWatts) {
        charge.update(chargeTenths, chargeStatus);
        int sign = batteryWatts == null ? 0 : Long.signum(Math.round(batteryWatts));
        int deltaColor = sign > 0 ? CHARGING : sign < 0 ? DISCHARGING : SECONDARY;
        delta.icon.setColorFilter(deltaColor);
        delta.icon.setRotation(sign < 0 ? 180 : 0);
        delta.update(deltaText, batteryWatts == null ? SECONDARY : sign == 0 ? TEXT : deltaColor);
        production.update(solarText, hasSolar ? TEXT : SECONDARY);
        yield.update(yieldText, hasYield ? TEXT : SECONDARY);
        load.update(loadWatts == null ? "—" : Math.round(loadWatts) + " W", TEXT);
    }

    private void addRow(Metric left, Metric right, int margin) {
        LinearLayout row = new LinearLayout(activity);
        LayoutParams first = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
        first.rightMargin = activity.dp(10);
        row.addView(left, first);
        row.addView(right, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        LayoutParams rowLayout = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowLayout.topMargin = margin;
        addView(row, rowLayout);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static void setText(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    private final class Metric extends LinearLayout {
        private final ImageView icon;
        private final TextView value;

        Metric(String title, int symbol, int accent) {
            super(activity);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(activity.dp(80));
            setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(12));
            GradientDrawable background = new GradientDrawable();
            background.setColor(TILE);
            background.setCornerRadius(activity.dp(18));
            setBackground(background);
            setScreenReaderFocusable(true);

            LinearLayout caption = new LinearLayout(activity);
            caption.setGravity(Gravity.CENTER_VERTICAL);
            icon = new ImageView(activity);
            icon.setImageResource(symbol);
            icon.setColorFilter(accent);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams iconLayout = new LayoutParams(activity.dp(18), activity.dp(18));
            iconLayout.rightMargin = activity.dp(8);
            caption.addView(icon, iconLayout);
            caption.addView(text(title, 13, SECONDARY));
            addView(caption);

            value = text("—", 24, TEXT);
            value.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            LayoutParams valueLayout = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            valueLayout.topMargin = activity.dp(6);
            addView(value, valueLayout);
        }

        void update(String next, int color) {
            // Längere Bluetooth-Hinweise brauchen weniger Schriftgröße als die Messwerte.
            int size = next.length() > 12 ? 16 : 24;
            if (!TextUtils.equals(value.getText(), next)) value.setTextSize(size);
            setText(value, next);
            if (value.getCurrentTextColor() != color) value.setTextColor(color);
        }
    }

    private final class ChargeRing extends FrameLayout {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final TextView value;
        private final TextView caption;
        private Integer chargeTenths;

        ChargeRing() {
            super(activity);
            setWillNotDraw(false);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(activity.dp(11));
            stroke.setStrokeCap(Paint.Cap.ROUND);

            LinearLayout center = new LinearLayout(activity);
            center.setOrientation(VERTICAL);
            center.setGravity(Gravity.CENTER);
            center.setPadding(activity.dp(16), 0, activity.dp(16), 0);
            value = text("—", 36, TEXT);
            value.setGravity(Gravity.CENTER);
            value.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            value.setMaxLines(1);
            value.setAutoSizeTextTypeUniformWithConfiguration(16, 36, 1, TypedValue.COMPLEX_UNIT_SP);
            center.addView(value, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            caption = text("Ladestand", 14, SECONDARY);
            caption.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams captionLayout = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            captionLayout.topMargin = activity.dp(6);
            center.addView(caption, captionLayout);
            addView(center, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            setScreenReaderFocusable(true);
        }

        void update(Integer tenths, String status) {
            if (tenths != null) {
                if (!tenths.equals(chargeTenths)) {
                    String amount = String.format(Locale.GERMANY, "%.1f", tenths / 10.0);
                    SpannableString display = new SpannableString(amount + " %");
                    display.setSpan(new RelativeSizeSpan(0.46f), amount.length(), display.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    display.setSpan(new ForegroundColorSpan(SECONDARY), amount.length(), display.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    value.setText(display);
                }
                setText(caption, "Ladestand");
            } else {
                setText(value, "—");
                setText(caption, "Ladestand\n" + status);
            }
            if (!Objects.equals(chargeTenths, tenths)) {
                chargeTenths = tenths;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float inset = stroke.getStrokeWidth() / 2;
            bounds.set(inset, inset, getWidth() - inset, getHeight() - inset);
            stroke.setColor(TRACK);
            canvas.drawOval(bounds, stroke);
            if (chargeTenths != null && chargeTenths > 0) {
                stroke.setColor(RING);
                canvas.drawArc(bounds, -90, chargeTenths * 0.36f, false, stroke);
            }
        }
    }
}
