package com.local.absvolume;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Толстый ползунок-«таблетка», как регулировка яркости в шторке. Значение 0..1. */
public class ThickSlider extends View {
    /** Шкала: позиция пальца 0..1 <-> громкость 0..1. */
    public interface Curve {
        float toLevel(float pos);
        float toPos(float level);
    }

    public static final Curve LINEAR = new Curve() {
        public float toLevel(float x) { return x; }
        public float toPos(float p) { return p; }
    };

    private Curve curve = LINEAR;
    private int heightDp = 72;

    public void setHeightDp(int h) { heightDp = h; requestLayout(); }
    private boolean scrub;
    private boolean moon;

    /** Иконка луны вместо динамика (для ночного света). */
    public void setMoonIcon(boolean on) { moon = on; invalidate(); }

    public void setCurve(Curve c) { curve = c; }

    /** Точная подстройка: чем ниже палец уходит от ползунка, тем медленнее он двигается. */
    public void setScrub(boolean on) { scrub = on; }

    public interface Listener {
        void onChanged(float value, boolean fromUser);
    }

    private float value;
    private Listener listener;
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path clip = new Path();
    private final Path speaker = new Path();
    private String text = "";
    private boolean dragging;
    private float downX, downValue, lastX;
    private int lastHapticBucket = -1;

    public ThickSlider(Context c, int trackColor, int fillColor, int iconColor) {
        super(c);
        track.setColor(trackColor);
        fill.setColor(fillColor);
        icon.setColor(iconColor);
        icon.setStyle(Paint.Style.FILL);
        label.setColor(iconColor);
        label.setTextAlign(Paint.Align.RIGHT);
        label.setFakeBoldText(true);
        setClickable(true);
        setFocusable(true);
    }

    public void setListener(Listener l) { listener = l; }

    /** Текущая громкость (уже через шкалу). */
    public float getValue() { return clamp(curve.toLevel(value)); }

    public void setValue(float level) {
        if (dragging) return; // не перебивать палец
        value = clamp(curve.toPos(clamp(level)));
        invalidate();
    }

    public void setText(String t) { text = t; invalidate(); }

    public void setColors(int trackColor, int fillColor) {
        track.setColor(trackColor);
        fill.setColor(fillColor);
        invalidate();
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

    @Override
    protected void onMeasure(int w, int h) {
        int height = (int) (heightDp * getResources().getDisplayMetrics().density);
        setMeasuredDimension(MeasureSpec.getSize(w), height);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), rad = h / 2f;
        r.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        c.drawRect(r, track);
        // заливка: всегда хотя бы круг под иконку
        float fw = h + (w - h) * value;
        c.drawRoundRect(0, 0, fw, h, rad, rad, fill);
        c.restore();

        float s = h * 0.36f, cx = rad, cy = h / 2f;
        if (moon) {
            // полумесяц: круг минус смещённый круг
            Path a = new Path(), b = new Path();
            a.addCircle(cx, cy, s * 0.55f, Path.Direction.CW);
            b.addCircle(cx + s * 0.32f, cy - s * 0.22f, s * 0.45f, Path.Direction.CW);
            a.op(b, Path.Op.DIFFERENCE);
            c.drawPath(a, icon);
            label.setTextSize(h * 0.26f);
            c.drawText(text, w - rad * 0.8f, cy + label.getTextSize() * 0.36f, label);
            return;
        }
        // иконка динамика
        speaker.reset();
        speaker.moveTo(cx - s * 0.55f, cy - s * 0.22f);
        speaker.lineTo(cx - s * 0.2f, cy - s * 0.22f);
        speaker.lineTo(cx + s * 0.25f, cy - s * 0.55f);
        speaker.lineTo(cx + s * 0.25f, cy + s * 0.55f);
        speaker.lineTo(cx - s * 0.2f, cy + s * 0.22f);
        speaker.lineTo(cx - s * 0.55f, cy + s * 0.22f);
        speaker.close();
        c.drawPath(speaker, icon);

        label.setTextSize(h * 0.26f);
        c.drawText(text, w - rad * 0.8f, cy + label.getTextSize() * 0.36f, label);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        float usable = Math.max(1f, getWidth() - getHeight());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                downX = e.getX();
                lastX = downX;
                downValue = value;
                return true;
            case MotionEvent.ACTION_MOVE:
                // как в шторке: тянем относительно места касания
                if (scrub) {
                    float dy = Math.max(0f, e.getY() - getHeight());
                    float k = 1f / (1f + dy / (60 * getResources().getDisplayMetrics().density));
                    update(value + (e.getX() - lastX) / usable * k);
                    lastX = e.getX();
                } else {
                    update(downValue + (e.getX() - downX) / usable);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (Math.abs(e.getX() - downX) < 8 * getResources().getDisplayMetrics().density) {
                    // короткое нажатие — прыгнуть в точку
                    update((e.getX() - getHeight() / 2f) / usable);
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void update(float v) {
        value = clamp(v);
        int bucket = Math.round(value * 20);
        if (bucket != lastHapticBucket) {
            lastHapticBucket = bucket;
            performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK);
        }
        invalidate();
        if (listener != null) listener.onChanged(getValue(), true);
    }
}
