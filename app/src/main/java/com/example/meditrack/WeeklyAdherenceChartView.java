package com.example.meditrack;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

/**
 * Custom 7-day rounded vertical bar chart showing daily medication adherence percentages.
 */
public class WeeklyAdherenceChartView extends View {

    private String[] labels = new String[]{"M", "T", "W", "T", "F", "S", "S"};
    private int[] percents = new int[]{0, 0, 0, 0, 0, 0, 0};

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public WeeklyAdherenceChartView(Context context) {
        super(context);
        init(context);
    }

    public WeeklyAdherenceChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public WeeklyAdherenceChartView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        trackPaint.setColor(ContextCompat.getColor(context, R.color.chartRingBg));
        trackPaint.setStyle(Paint.Style.FILL);

        barPaint.setColor(ContextCompat.getColor(context, R.color.colorPrimary));
        barPaint.setStyle(Paint.Style.FILL);

        labelPaint.setColor(ContextCompat.getColor(context, R.color.textSecondary));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(30f);

        valuePaint.setColor(ContextCompat.getColor(context, R.color.textPrimary));
        valuePaint.setTextAlign(Paint.Align.CENTER);
        valuePaint.setTextSize(26f);
        valuePaint.setFakeBoldText(true);
    }

    public void setWeeklyData(String[] dayLabels, int[] dayPercents) {
        if (dayLabels != null && dayLabels.length == 7) this.labels = dayLabels;
        if (dayPercents != null && dayPercents.length == 7) this.percents = dayPercents;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float topPad = 40f;
        float bottomPad = 48f;
        float chartHeight = Math.max(20f, h - topPad - bottomPad);
        float slotWidth = w / 7f;
        float barWidth = Math.min(slotWidth * 0.45f, 44f);
        float cornerRadius = barWidth / 2f;

        for (int i = 0; i < 7; i++) {
            float cx = slotWidth * i + slotWidth / 2f;
            float left = cx - barWidth / 2f;
            float right = cx + barWidth / 2f;
            float bottom = h - bottomPad;

            // Background track
            rect.set(left, topPad, right, bottom);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, trackPaint);

            // Filled bar
            int pct = Math.max(0, Math.min(100, percents[i]));
            if (pct > 0) {
                float fillHeight = Math.max(barWidth * 0.6f, chartHeight * (pct / 100f));
                rect.set(left, bottom - fillHeight, right, bottom);
                barPaint.setColor(ContextCompat.getColor(getContext(),
                        pct >= 80 ? R.color.colorSuccess : R.color.colorPrimary));
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, barPaint);
                canvas.drawText(pct + "%", cx, bottom - fillHeight - 10f, valuePaint);
            } else {
                canvas.drawText("0%", cx, topPad - 10f, valuePaint);
            }

            // Day label
            String lbl = labels[i] != null ? labels[i] : "";
            canvas.drawText(lbl, cx, h - 12f, labelPaint);
        }
    }
}
