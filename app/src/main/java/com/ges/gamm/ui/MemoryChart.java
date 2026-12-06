package com.ges.gamm.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class MemoryChart extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();
    private final Path area = new Path();
    private final List<Float> points;
    private final int line;
    private final int grid;
    private final float scale;
    private LinearGradient gradient;

    public MemoryChart(Context context, AttributeSet attrs) {
        this(context, attrs, Collections.emptyList(), new Palette(context).primary,
                new Palette(context).outline);
    }

    MemoryChart(Context context, List<Float> points, int line, int grid) {
        this(context, null, points, line, grid);
    }

    private MemoryChart(Context context, AttributeSet attrs, List<Float> points, int line, int grid) {
        super(context, attrs);
        this.points = new ArrayList<>(points);
        this.line = line;
        this.grid = grid;
        scale = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        float margin = 4 * scale;
        float chartHeight = Math.max(0, height - 2 * margin);
        gradient = chartHeight == 0 ? null : new LinearGradient(0, margin, 0, margin + chartHeight,
                (line & 0x00ffffff) | 0x44000000, line & 0x00ffffff, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float margin = 4 * scale;
        float width = Math.max(0, getWidth() - 2 * margin);
        float height = Math.max(0, getHeight() - 2 * margin);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(grid);
        paint.setStrokeWidth(scale);
        for (int i = 0; i <= 4; i++) {
            float y = margin + height * i / 4f;
            canvas.drawLine(margin, y, margin + width, y, paint);
        }
        if (points.isEmpty()) return;
        float step = width / Math.max(1, points.size() - 1);
        float x = margin;
        float y = margin + height * (1f - points.get(0));
        curve.reset();
        curve.moveTo(x, y);
        for (int i = 1; i < points.size(); i++) {
            x = margin + step * i;
            y = margin + height * (1f - points.get(i));
            curve.lineTo(x, y);
        }
        if (points.size() > 1 && height > 0) {
            area.set(curve);
            area.lineTo(x, margin + height);
            area.lineTo(margin, margin + height);
            area.close();
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(gradient);
            canvas.drawPath(area, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f * scale);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(line);
            canvas.drawPath(curve, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(line);
        canvas.drawCircle(x, y, 3 * scale, paint);
    }
}
