package com.gathin.tvremote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.function.IntConsumer;

/** A swipe is a D-pad direction, a tap is OK, and a swipe that is held keeps moving. */
@SuppressLint("ViewConstructor")
final class TouchPad extends View {
    private static final long REPEAT_MS = 170;

    private final IntConsumer key;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final float step;
    private float startX;
    private float startY;
    private float dotX = -1;
    private float dotY;
    private float dotAlpha;
    private boolean moved;
    private int holding;
    private final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            send(holding);
            handler.postDelayed(this, REPEAT_MS);
        }
    };

    TouchPad(Context context, IntConsumer key) {
        super(context);
        this.key = key;
        float density = getResources().getDisplayMetrics().density;
        step = 36 * density;
        fill.setColor(Ui.CARD);
        hint.setColor(Ui.MUTED);
        hint.setTextSize(12 * density);
        hint.setTextAlign(Paint.Align.CENTER);
        dot.setColor(Ui.ACCENT);
    }

    private void send(int code) {
        key.accept(code);
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float r = 20 * getResources().getDisplayMetrics().density;
        box.set(0, 0, getWidth(), getHeight());
        canvas.drawRoundRect(box, r, r, fill);
        canvas.drawText(getContext().getString(R.string.pad_hint), getWidth() / 2f, getHeight() - hint.getTextSize(), hint);
        if (dotAlpha > 0) {
            dot.setAlpha((int) (dotAlpha * 90));
            canvas.drawCircle(dotX, dotY, step * (1.6f - dotAlpha * 0.6f), dot);
            dotAlpha -= 0.08f;
            postInvalidateOnAnimation();
        }
    }

    private void flash(float x, float y) {
        dotX = x;
        dotY = y;
        dotAlpha = 1f;
        invalidate();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                startX = e.getX();
                startY = e.getY();
                moved = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - startX;
                float dy = e.getY() - startY;
                if (Math.hypot(dx, dy) < step) return true;
                int code = Math.abs(dx) > Math.abs(dy)
                        ? (dx > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT)
                        : (dy > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP);
                send(code);
                flash(e.getX(), e.getY());
                moved = true;
                startX = e.getX();
                startY = e.getY();
                holding = code;
                handler.removeCallbacks(repeat);
                handler.postDelayed(repeat, REPEAT_MS * 2);
                return true;
            }
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(repeat);
                if (!moved) {
                    send(KeyEvent.KEYCODE_DPAD_CENTER);
                    flash(e.getX(), e.getY());
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(repeat);
                return true;
            default:
                return true;
        }
    }
}
