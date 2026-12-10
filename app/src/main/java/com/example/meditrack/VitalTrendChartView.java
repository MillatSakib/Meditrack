package com.example.meditrack;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Custom line chart visualizing chronological trends for the selected vital type.
 */
public class VitalTrendChartView extends View {

    private final List<Double> primaryValues = new ArrayList<>();
    private final List<Double> secondaryValues = new ArrayList<>();
    private boolean showSecondary = false;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint secondaryLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public VitalTrendChartView(Context context) {
        super(context);
        init(context);
    }

    public VitalTrendChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public VitalTrendChartView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        gridPaint.setColor(ContextCompat.getColor(context, R.color.divider));
        gridPaint.setStrokeWidth(2f);

        linePaint.setColor(ContextCompat.getColor(context, R.color.colorPrimary));
        linePaint.setStrokeWidth(6f);
        linePaint.setStyle(Paint.Style.STROKE);

        secondaryLinePaint.setColor(ContextCompat.getColor(context, R.color.colorInfo));
        secondaryLinePaint.setStrokeWidth(5f);
        secondaryLinePaint.setStyle(Paint.Style.STROKE);

        dotPaint.setColor(ContextCompat.getColor(context, R.color.colorPrimary));
        dotPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(ContextCompat.getColor(context, R.color.textSecondary));
        textPaint.setTextSize(26f);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setVitalHistory(List<DatabaseHelper.VitalRecord> newestFirst, boolean isBloodPressure) {
        primaryValues.clear();
        secondaryValues.clear();
        showSecondary = isBloodPressure;

        if (newestFirst != null) {
            int take = Math.min(10, newestFirst.size());
            List<DatabaseHelper.VitalRecord> chronological = new ArrayList<>(newestFirst.subList(0, take));
            Collections.reverse(chronological);
            for (DatabaseHelper.VitalRecord r : chronological) {
                primaryValues.add(r.valuePrimary);
                secondaryValues.add(r.valueSecondary);
            }
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (primaryValues.isEmpty()) {
            canvas.drawText("Log vitals to see your trend chart", w / 2f, h / 2f, textPaint);
            return;
        }

        float padL = 44f, padR = 44f, padT = 36f, padB = 34f;
        float chartW = Math.max(20f, w - padL - padR);
        float chartH = Math.max(20f, h - padT - padB);

        // Find min/max
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (int i = 0; i < primaryValues.size(); i++) {
            min = Math.min(min, primaryValues.get(i));
            max = Math.max(max, primaryValues.get(i));
            if (showSecondary && secondaryValues.get(i) > 0) {
                min = Math.min(min, secondaryValues.get(i));
                max = Math.max(max, secondaryValues.get(i));
            }
        }
        if (Math.abs(max - min) < 1.0) {
            min -= 5;
            max += 5;
        }
        double range = max - min;

        // Horizontal reference lines
        canvas.drawLine(padL, padT, w - padR, padT, gridPaint);
        canvas.drawLine(padL, padT + chartH / 2f, w - padR, padT + chartH / 2f, gridPaint);
        canvas.drawLine(padL, padT + chartH, w - padR, padT + chartH, gridPaint);

        int count = primaryValues.size();
        float stepX = count > 1 ? chartW / (count - 1) : 0f;

        // Draw primary series
        float prevX = 0, prevY = 0;
        for (int i = 0; i < count; i++) {
            float x = count == 1 ? (padL + chartW / 2f) : (padL + i * stepX);
            float y = (float) (padT + chartH - ((primaryValues.get(i) - min) / range) * chartH);
            if (i > 0) canvas.drawLine(prevX, prevY, x, y, linePaint);
            prevX = x;
            prevY = y;
        }
        // Draw secondary series for BP
        if (showSecondary) {
            float sPrevX = 0, sPrevY = 0;
            for (int i = 0; i < count; i++) {
                float x = count == 1 ? (padL + chartW / 2f) : (padL + i * stepX);
                float y = (float) (padT + chartH - ((secondaryValues.get(i) - min) / range) * chartH);
                if (i > 0) canvas.drawLine(sPrevX, sPrevY, x, y, secondaryLinePaint);
                dotPaint.setColor(ContextCompat.getColor(getContext(), R.color.colorInfo));
                canvas.drawCircle(x, y, 8f, dotPaint);
                sPrevX = x;
                sPrevY = y;
            }
        }

        // Draw primary dots & values
        dotPaint.setColor(ContextCompat.getColor(getContext(), R.color.colorPrimary));
        for (int i = 0; i < count; i++) {
            float x = count == 1 ? (padL + chartW / 2f) : (padL + i * stepX);
            float y = (float) (padT + chartH - ((primaryValues.get(i) - min) / range) * chartH);
            canvas.drawCircle(x, y, 9f, dotPaint);
            String lbl = showSecondary
                    ? String.format(Locale.US, "%.0f/%.0f", primaryValues.get(i), secondaryValues.get(i))
                    : String.format(Locale.US, "%.1f", primaryValues.get(i));
            if (i == 0 || i == count - 1 || count <= 5) {
                canvas.drawText(lbl, x, Math.max(24f, y - 14f), textPaint);
            }
        }
    }
}
