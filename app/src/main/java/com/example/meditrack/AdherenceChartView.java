package com.example.meditrack;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;
import android.graphics.LinearGradient;
import android.graphics.Shader;

/**
 * Custom View that draws a 2D Progress Ring representing
 * the percentage of medicines taken vs. scheduled.
 */
public class AdherenceChartView extends View {

    private Paint ringBgPaint;
    private Paint ringFgPaint;
    private Paint textPaint;
    private Paint labelPaint;
    private Paint legendTakenPaint;
    private Paint legendMissedPaint;
    private Paint legendTextPaint;

    private RectF ringRect;
    private LinearGradient ringGradient;

    private int totalMeds = 0;
    private int takenMeds = 0;
    private float animatedSweep = 0f;
    private float targetSweep = 0f;

    // Colors
    private int colorTaken;
    private int colorMissed;
    private int colorRingBg;

    public AdherenceChartView(Context context) {
        super(context);
        init(context);
    }

    public AdherenceChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public AdherenceChartView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        colorTaken = ContextCompat.getColor(context, R.color.chartTaken);
        colorMissed = ContextCompat.getColor(context, R.color.chartMissed);
        colorRingBg = ContextCompat.getColor(context, R.color.chartRingBg);

        // Background ring paint
        ringBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringBgPaint.setStyle(Paint.Style.STROKE);
        ringBgPaint.setStrokeWidth(28f);
        ringBgPaint.setStrokeCap(Paint.Cap.ROUND);
        ringBgPaint.setColor(colorRingBg);

        // Foreground ring paint (progress)
        ringFgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringFgPaint.setStyle(Paint.Style.STROKE);
        ringFgPaint.setStrokeWidth(28f);
        ringFgPaint.setStrokeCap(Paint.Cap.ROUND);
        ringFgPaint.setColor(colorTaken);

        // Center percentage text
        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setColor(ContextCompat.getColor(context, R.color.textPrimary));

        // Label text below percentage
        labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        labelPaint.setColor(ContextCompat.getColor(context, R.color.textSecondary));

        // Legend paints
        legendTakenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        legendTakenPaint.setColor(colorTaken);

        legendMissedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        legendMissedPaint.setColor(colorMissed);

        legendTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        legendTextPaint.setTextSize(28f);
        legendTextPaint.setColor(ContextCompat.getColor(context, R.color.textSecondary));
        legendTextPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));

        ringRect = new RectF();
    }

    /**
     * Set adherence data and trigger animation
     * @param taken number of medicines marked as taken
     * @param total total number of scheduled medicines
     */
    public void setAdherenceData(int taken, int total) {
        this.takenMeds = taken;
        this.totalMeds = total;

        if (total > 0) {
            targetSweep = (float) taken / total * 360f;
        } else {
            targetSweep = 0f;
        }
        animatedSweep = 0f;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float padding = 20f;
        float ringSize = Math.min(w * 0.55f, h - padding * 2);
        float ringCenterX = w * 0.35f;
        float ringCenterY = h / 2f;
        float ringRadius = ringSize / 2f - 14f;

        ringRect.set(
                ringCenterX - ringRadius,
                ringCenterY - ringRadius,
                ringCenterX + ringRadius,
                ringCenterY + ringRadius
        );

        if (ringRect.width() > 0) {
            int gradStart = ContextCompat.getColor(getContext(), R.color.chartRingGradStart);
            int gradEnd = ContextCompat.getColor(getContext(), R.color.chartRingGradEnd);
            ringGradient = new LinearGradient(
                    ringRect.left, ringRect.top,
                    ringRect.right, ringRect.bottom,
                    gradStart,
                    gradEnd,
                    Shader.TileMode.CLAMP);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        int width = getWidth();
        int height = getHeight();

        // Dimensions are now handled in onSizeChanged for efficiency
        float ringCenterX = width * 0.35f;
        float ringCenterY = height / 2f;
        float ringRadius = ringRect.width() / 2f;

        if (ringRadius <= 0) return;

        // Draw background ring
        canvas.drawArc(ringRect, 0, 360, false, ringBgPaint);

        // Animate the foreground arc
        if (animatedSweep < targetSweep) {
            animatedSweep += Math.max(2f, (targetSweep - animatedSweep) * 0.1f);
            if (animatedSweep > targetSweep) {
                animatedSweep = targetSweep;
            }
            postInvalidateDelayed(16);
        }

        // Apply pre-allocated gradient to foreground arc
        if (animatedSweep > 0) {
            ringFgPaint.setShader(ringGradient);
            canvas.drawArc(ringRect, -90, animatedSweep, false, ringFgPaint);
        }

        // Draw percentage text in center
        float percentage = totalMeds > 0 ? (float) takenMeds / totalMeds * 100f : 0f;
        textPaint.setTextSize(ringRadius * 0.55f);
        canvas.drawText(
                String.format("%.0f%%", percentage),
                ringCenterX,
                ringCenterY + textPaint.getTextSize() * 0.35f,
                textPaint
        );

        // Label below percentage
        labelPaint.setTextSize(ringRadius * 0.2f);
        canvas.drawText(
                "Adherence",
                ringCenterX,
                ringCenterY + ringRadius * 0.55f,
                labelPaint
        );

        // Draw legend on the right side
        float legendX = width * 0.65f;
        float legendY = height * 0.3f;
        float dotSize = 12f;
        float legendSpacing = 50f;

        // Taken legend
        canvas.drawCircle(legendX, legendY, dotSize, legendTakenPaint);
        legendTextPaint.setTextSize(28f);
        canvas.drawText("Taken: " + takenMeds, legendX + dotSize * 2 + 8, legendY + 10, legendTextPaint);

        // Pending legend
        legendY += legendSpacing;
        canvas.drawCircle(legendX, legendY, dotSize, legendMissedPaint);
        int pending = Math.max(0, totalMeds - takenMeds);
        canvas.drawText("Pending: " + pending, legendX + dotSize * 2 + 8, legendY + 10, legendTextPaint);

        // Total legend
        legendY += legendSpacing;
        Paint totalDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        totalDotPaint.setColor(ContextCompat.getColor(getContext(), R.color.colorPrimaryDark));
        canvas.drawCircle(legendX, legendY, dotSize, totalDotPaint);
        canvas.drawText("Total: " + totalMeds, legendX + dotSize * 2 + 8, legendY + 10, legendTextPaint);
    }
}
