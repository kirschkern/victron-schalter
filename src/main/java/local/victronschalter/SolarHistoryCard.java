package local.victronschalter;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class SolarHistoryCard extends LinearLayout {
    private static final int MUTED = 0xFFBDBDBD;
    private static final int YIELD = 0xFFFFFFFF;
    private static final int AVERAGE = 0xFF8BDAD3;
    private static final int YIELD_BACKGROUND = 0xD91C1C1C;
    private static final String LINE_PREFERENCE = "solar_history_line";
    private static final int BAR_DAY_WIDTH = 66;
    private static final int PLOT_HEIGHT = 280;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.", Locale.GERMANY);

    private final MainActivity activity;
    private final Plot plot;
    private final HorizontalScrollView scroll;
    private final TextView totals;
    private final TextView extremes;
    private final TextView syncStatus;
    private final Button diagnosticButton;
    private final ImageButton barsButton;
    private final ImageButton lineButton;
    private SolarHistory.Window window;
    private int selected = -1;
    private boolean lineMode;

    SolarHistoryCard(MainActivity activity, Runnable copyDiagnostic) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);
        int inset = activity.dp(16);
        setPadding(activity.dp(12), activity.dp(10), inset, activity.dp(8));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xFF3B3B3B);
        background.setCornerRadius(activity.dp(18));
        setBackground(background);

        TextView title = text("Solarertrag · 30 Tage", 18, SolarDashboard.TEXT);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setAccessibilityHeading(true);

        // Diagrammtyp in der Kopfzeile wechseln. Die Symbole haben Namen für TalkBack.
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        barsButton = addChartButton(header, R.drawable.ic_history_bars, "Balkendiagramm", false);
        lineButton = addChartButton(header, R.drawable.ic_history_line, "Liniendiagramm", true);
        addView(header);
        lineMode = MainActivity.appPreferences(activity).getBoolean(LINE_PREFERENCE, false);
        totals = text("", 13, AVERAGE);
        extremes = text("", 12, MUTED);
        addView(totals);
        addView(extremes);

        plot = new Plot();
        scroll = new HorizontalScrollView(activity);
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(plot, new HorizontalScrollView.LayoutParams(0, 0));
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        showChartMode();

        syncStatus = text("", 13, MUTED);
        addView(syncStatus);

        diagnosticButton = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        diagnosticButton.setText("Diagnose kopieren");
        diagnosticButton.setAllCaps(false);
        diagnosticButton.setOnClickListener(view -> copyDiagnostic.run());
        addView(diagnosticButton);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int viewport = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int axis = plot.axisWidth();
        int day = Math.max(1, Math.min(activity.dp(BAR_DAY_WIDTH), (viewport - axis) / 4));

        // Die Linie passt ganz hinein. Die Balken behalten auf schmalen Displays Platz für vier Tage.
        plot.getLayoutParams().width = lineMode ? Math.max(0, viewport) : axis + day * SolarHistory.DAYS;
        plot.getLayoutParams().height = activity.dp(PLOT_HEIGHT);
        super.onMeasure(widthSpec, heightSpec);
    }

    void update(SolarHistory.Window next, boolean updating, String status, boolean hasDiagnostic) {
        diagnosticButton.setVisibility(hasDiagnostic && !updating ? View.VISIBLE : View.GONE);
        syncStatus.setVisibility(status == null ? View.GONE : View.VISIBLE);
        if (!TextUtils.equals(syncStatus.getText(), status)) syncStatus.setText(status);
        if (next.equals(window)) return;
        if (window == null || !window.today().equals(next.today())) selected = -1;
        int oldAxis = plot.axisWidth();
        window = next;
        if (oldAxis != plot.axisWidth()) plot.requestLayout();

        String summary = "Noch keine Tageswerte";
        if (next.count() > 0) {
            summary = "Ø " + energy(next.averageWh()) + " · Gesamt " + energy(next.totalWh());
            if (next.count() < SolarHistory.DAYS) summary += " · " + next.count() + "/30 Tage";
            if (next.partial()) summary += " · teils Zwischenstände";
            extremes.setText("Min " + datedEnergy(next.minYield()) + " · Max " + datedEnergy(next.maxYield()));
        }
        totals.setText(summary);
        extremes.setVisibility(next.count() > 0 ? View.VISIBLE : View.GONE);
        refreshPlot();
    }

    private void refreshPlot() {
        String description = lineMode ? "Liniendiagramm für 30 Tage" : "Balkendiagramm für 30 Tage";
        if (lineMode && selected >= 0) {
            description += ". " + selectedLabel();
            if (dayAt(selected) != null && dayAt(selected).reachedFloat()) description += ". Erhaltungsladung erreicht";
        }
        plot.setContentDescription(description);
        plot.invalidate();
    }

    private String selectedLabel() {
        SolarHistory.Day day = dayAt(selected);
        String value = day == null ? "Keine Daten" : day.wh() + " Wh · " + maximumLabel(day);
        return DATE.format(dateAt(selected)) + " · " + value;
    }

    private SolarHistory.Day dayAt(int column) {
        return window.days().get(dayIndexAt(column));
    }

    private LocalDate dateAt(int column) {
        return window.today().minusDays(SolarHistory.DAYS - 1 - dayIndexAt(column));
    }

    private int dayIndexAt(int column) {
        // Die gespeicherten Tage laufen vom ältesten zum jüngsten. Nur die Balken drehen diese Reihenfolge um.
        return lineMode ? column : SolarHistory.DAYS - 1 - column;
    }

    private static String maximumLabel(SolarHistory.Day day) {
        return day.maxWatts() == null ? "max —" : "max " + day.maxWatts() + " W";
    }

    private ImageButton addChartButton(LinearLayout parent, int icon, String label, boolean line) {
        ImageButton button = new ImageButton(activity);
        button.setImageResource(icon);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(view -> {
            if (lineMode == line) return;

            lineMode = line;
            MainActivity.appPreferences(activity).edit().putBoolean(LINE_PREFERENCE, line).apply();
            showChartMode();
        });
        parent.addView(button, new LayoutParams(activity.dp(48), activity.dp(48)));
        return button;
    }

    private void showChartMode() {
        selectChartButton(barsButton, !lineMode);
        selectChartButton(lineButton, lineMode);
        selected = -1;
        scroll.scrollTo(0, 0);
        scroll.setHorizontalScrollBarEnabled(!lineMode);
        plot.setClickable(lineMode);
        plot.requestLayout();
        refreshPlot();
    }

    private void selectChartButton(ImageButton button, boolean active) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(active ? 0xFF555555 : 0x003B3B3B);
        surface.setCornerRadius(activity.dp(10));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25FFFFFF), surface, null));
        button.setColorFilter(active ? YIELD : MUTED);
        button.setSelected(active);
    }

    private static String energy(double wh) {
        return String.format(Locale.GERMANY, "%.2f kWh", wh / 1000);
    }

    private static String datedEnergy(SolarHistory.DatedYield day) {
        return energy(day.wh()) + " (" + DATE.format(day.date()) + ")";
    }

    private TextView text(String content, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setPadding(0, activity.dp(1), 0, activity.dp(2));
        return view;
    }

    private final class Plot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect dashes;

        Plot() {
            super(activity);
            dashes = new DashPathEffect(new float[]{activity.dp(5), activity.dp(4)}, 0);
            setFocusable(true);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(resolveSize(getLayoutParams().width, widthSpec),
                    resolveSize(getLayoutParams().height, heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (window == null) return;

            float left = axisWidth();
            float right = getWidth();
            float spacing = (right - left) / SolarHistory.DAYS;
            if (spacing <= 0) return;

            float top = activity.dp(23);
            float bottom = getHeight() - activity.dp(43);
            double step = axisStep();
            double ceiling = step * 3;

            // Die Achse verwendet wie die Tageswerte Wh.
            paint.setTextSize(activity.dp(10));
            paint.setTextAlign(Paint.Align.RIGHT);
            for (int i = 0; i <= 3; i++) {
                float y = bottom - (bottom - top) * i / 3;
                paint.setColor(0xFF555555);
                paint.setStrokeWidth(activity.dp(1));
                canvas.drawLine(left, y, right, y, paint);
                paint.setColor(MUTED);
                canvas.drawText(Long.toString(Math.round(i * step)),
                        left - activity.dp(4), y + activity.dp(4), paint);
            }

            float previousY = Float.NaN;
            for (int index = 0; index < SolarHistory.DAYS; index++) {
                SolarHistory.Day day = dayAt(index);
                float center = left + spacing * (index + 0.5f);
                if (lineMode && index == selected) {
                    paint.setColor(MUTED);
                    paint.setStrokeWidth(activity.dp(1));
                    canvas.drawLine(center, top, center, bottom, paint);
                }
                if (day == null) {
                    previousY = Float.NaN;
                    continue;
                }

                float height = (float) ((bottom - top) * day.wh() / ceiling);
                if (lineMode) {
                    float y = bottom - height;
                    drawPoint(canvas, day, center, y, spacing, previousY);
                    previousY = y;
                } else {
                    float half = Math.max(1, spacing / 2 - activity.dp(2));
                    drawBar(canvas, day, center, bottom, Math.max(activity.dp(2), height), half);
                }
            }

            if (window.count() > 0) {
                float y = bottom - (float) ((bottom - top) * window.averageWh() / ceiling);
                paint.setColor(AVERAGE);
                paint.setStrokeWidth(activity.dp(2));
                paint.setPathEffect(dashes);
                canvas.drawLine(left, y, right, y, paint);
                paint.setPathEffect(null);
            }

            drawDates(canvas, left, bottom, spacing);
            if (lineMode) {
                if (selected >= 0) {
                    String label = selectedLabel();
                    paint.setColor(YIELD);
                    fitLabel(label, 12, right);
                    canvas.drawText(label, right / 2, activity.dp(13), paint);
                }
            } else {
                drawValues(canvas, left, top, bottom, spacing, ceiling);
            }
        }

        private void drawValues(Canvas canvas, float left, float top, float bottom, float spacing, double ceiling) {
            paint.setTextAlign(Paint.Align.CENTER);
            for (int index = 0; index < SolarHistory.DAYS; index++) {
                SolarHistory.Day day = dayAt(index);
                if (day == null) continue;

                float x = left + spacing * (index + 0.5f);
                float height = (float) ((bottom - top) * day.wh() / ceiling);
                String yield = day.wh() + " Wh";
                String maximum = maximumLabel(day);
                float baseline = bottom - Math.max(activity.dp(2), height) - activity.dp(6);
                drawYieldLabel(canvas, yield, x, baseline, spacing);

                paint.setColor(MUTED);
                fitLabel(maximum, 11, spacing - activity.dp(4));
                canvas.drawText(maximum, x, bottom + activity.dp(33), paint);
            }
        }

        private void drawYieldLabel(Canvas canvas, String label, float x, float baseline, float spacing) {
            fitLabel(label, 13, spacing - activity.dp(10));
            float half = paint.measureText(label) / 2 + activity.dp(3);
            float radius = activity.dp(3);

            // Die dunkle Fläche dämpft die zuvor gezeichnete Durchschnittslinie direkt hinter der Schrift.
            paint.setColor(YIELD_BACKGROUND);
            canvas.drawRoundRect(x - half, baseline + paint.ascent() - activity.dp(1),
                    x + half, baseline + paint.descent() + activity.dp(1), radius, radius, paint);
            paint.setColor(YIELD);
            canvas.drawText(label, x, baseline, paint);
        }

        private void drawPoint(Canvas canvas, SolarHistory.Day day, float x, float y, float spacing, float previousY) {
            paint.setColor(YIELD);
            paint.setStrokeWidth(activity.dp(2));
            if (!Float.isNaN(previousY)) canvas.drawLine(x - spacing, previousY, x, y, paint);
            if (day.reachedFloat()) paint.setColor(SolarDashboard.RING);
            canvas.drawCircle(x, y, day.reachedFloat() ? activity.dp(3) : activity.dp(2), paint);
        }

        private void drawBar(Canvas canvas, SolarHistory.Day day, float x, float bottom, float height, float half) {
            float top = bottom - height;
            paint.setColor(YIELD);
            canvas.drawRect(x - half, top, x + half, bottom, paint);
            if (!day.reachedFloat()) return;

            // Ohne gemessene Dauer zeigt eine kurze Kappe nur den beobachteten Wechsel.
            float length = day.floatPermille() > 0 ? height * day.floatPermille() / 1000 : activity.dp(4);
            float segment = Math.min(height, Math.max(activity.dp(2), length));
            paint.setColor(SolarDashboard.RING);
            canvas.drawRect(x - half, top, x + half, top + segment, paint);
        }

        private void drawDates(Canvas canvas, float left, float bottom, float spacing) {
            paint.setColor(MUTED);
            paint.setStrokeWidth(activity.dp(1));
            paint.setTextAlign(Paint.Align.CENTER);
            for (int index = 0; index < SolarHistory.DAYS; index++) {
                float x = left + spacing * (index + 0.5f);
                boolean showDate = !lineMode || index % 10 == 0 || index == SolarHistory.DAYS - 1;
                canvas.drawLine(x, bottom, x, bottom + activity.dp(showDate ? 4 : 2), paint);
                if (!showDate) continue;

                String date = DATE.format(dateAt(index));
                fitLabel(date, 11, (lineMode ? spacing * 5 : spacing) - activity.dp(2));
                float half = paint.measureText(date) / 2;
                float labelX = Math.max(left + half, Math.min(getWidth() - half, x));
                canvas.drawText(date, labelX, bottom + activity.dp(17), paint);
            }
        }

        private void fitLabel(String label, int size, float width) {
            float preferred = activity.dp(size);
            paint.setTextSize(preferred);
            float actual = paint.measureText(label);
            if (actual > width) paint.setTextSize(preferred * Math.max(1, width) / actual);
        }

        private int axisWidth() {
            paint.setTextSize(activity.dp(10));
            String topLabel = Long.toString(Math.round(axisStep() * 3));
            return (int) Math.ceil(paint.measureText(topLabel)) + activity.dp(4);
        }

        private double axisStep() {
            int maximum = window == null || window.maxYield() == null ? 0 : window.maxYield().wh();
            double target = Math.max(50, maximum / 3.0);
            double power = Math.pow(10, Math.floor(Math.log10(target)));
            for (double factor : new double[]{1, 2, 2.5, 3, 4, 5, 6, 8, 10}) {
                if (factor * power >= target) return factor * power;
            }
            return target;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int axis = axisWidth();
            if (lineMode && event.getActionMasked() == MotionEvent.ACTION_UP && window != null && getWidth() > axis) {
                int day = (int) ((event.getX() - axis) * SolarHistory.DAYS / (getWidth() - axis));
                int next = Math.max(0, Math.min(SolarHistory.DAYS - 1, day));
                selected = selected == next ? -1 : next;
                refreshPlot();
                performClick();
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override
        public boolean performClick() {
            super.performClick();
            return true;
        }
    }
}
