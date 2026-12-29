package com.george.evedashboardandroid;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

/**
 * A small battery that fills up with the charge level. Shows a bolt while plugged in, and turns
 * red when low and not plugged in.
 */
public final class BatteryIconView extends View {

    private static final int LOW_PERCENT = 20;

    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bolt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boltEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path boltShape = new Path();
    private final float dp;
    private int percent;
    private boolean pluggedIn;

    public BatteryIconView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(1.5f * dp);
        bolt.setColor(ContextCompat.getColor(context, R.color.dash_text));
        // A dark edge keeps the bolt readable over the fill.
        boltEdge.setColor(ContextCompat.getColor(context, R.color.dash_background));
        boltEdge.setStyle(Paint.Style.STROKE);
        boltEdge.setStrokeJoin(Paint.Join.ROUND);
        boltEdge.setStrokeWidth(3 * dp);
        setLevel(100, false);
    }

    /** Low and running down: worth a warning color. */
    static boolean isLow(int percent, boolean pluggedIn) {
        return !pluggedIn && percent <= LOW_PERCENT;
    }

    public void setLevel(int percent, boolean pluggedIn) {
        this.percent = Math.max(0, Math.min(100, percent));
        this.pluggedIn = pluggedIn;
        int color = ContextCompat.getColor(getContext(),
                isLow(percent, pluggedIn) ? R.color.dash_error : R.color.dash_text_dim);
        outline.setColor(color);
        fill.setColor(color);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        // A lightning bolt in the middle of the battery's body, as fractions of its height.
        float cx = (w - 3 * dp) / 2f;
        float[] points = {0.10f, 0.02f, -0.28f, 0.58f, -0.03f, 0.58f, -0.10f, 0.98f, 0.28f, 0.42f, 0.03f, 0.42f};
        boltShape.reset();
        for (int i = 0; i < points.length; i += 2) {
            float x = cx + points[i] * h;
            float y = points[i + 1] * h;
            if (i == 0) boltShape.moveTo(x, y);
            else boltShape.lineTo(x, y);
        }
        boltShape.close();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float bodyRight = getWidth() - 3 * dp;
        float half = outline.getStrokeWidth() / 2;
        canvas.drawRoundRect(half, half, bodyRight - half, getHeight() - half, 3 * dp, 3 * dp, outline);
        // The terminal on the right.
        canvas.drawRoundRect(bodyRight + 0.5f * dp, getHeight() * 0.3f,
                getWidth() - 0.5f * dp, getHeight() * 0.7f, dp, dp, fill);

        float inset = 3 * dp;
        float width = (bodyRight - 2 * inset) * percent / 100f;
        if (width > 0) {
            canvas.drawRoundRect(inset, inset, inset + width, getHeight() - inset, dp, dp, fill);
        }
        if (pluggedIn) {
            canvas.drawPath(boltShape, boltEdge);
            canvas.drawPath(boltShape, bolt);
        }
    }
}
