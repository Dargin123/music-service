package io.heavyswag.music;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

import static io.heavyswag.music.MusicStyle.dp;

final class MiniPlayerRow extends LinearLayout {
    private final Runnable openPlayer;
    private final int slop, openDistance;
    private float startX, startY;
    private boolean eligible, dragging;

    MiniPlayerRow(Context context, Runnable openPlayer) {
        super(context);
        this.openPlayer = openPlayer;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        slop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), dp(context, 14));
        openDistance = dp(context, 72);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = event.getX();
                startY = event.getY();
                eligible = true;
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                return detectSwipe(event);
            case MotionEvent.ACTION_POINTER_DOWN:
                eligible = false;
                dragging = true;
                return true;
            case MotionEvent.ACTION_CANCEL:
                eligible = false;
                break;
        }
        return super.onInterceptTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                detectSwipe(event);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                eligible = false;
                break;
            case MotionEvent.ACTION_UP:
                float up = startY - event.getY();
                float sideways = Math.abs(event.getX() - startX);
                if (dragging && eligible && up >= openDistance && up > sideways * 1.25f) openPlayer.run();
                eligible = false;
                dragging = false;
                break;
        }
        return true;
    }

    private boolean detectSwipe(MotionEvent event) {
        if (dragging) return true;
        if (!eligible || event.getPointerCount() != 1) return false;
        float up = startY - event.getY();
        float sideways = Math.abs(event.getX() - startX);
        if (up > slop && up > sideways * 1.25f) dragging = true;
        else if (up < -slop || (sideways > slop && sideways > Math.abs(up) * 1.25f)) {
            eligible = false;
            dragging = true;
        }
        return dragging;
    }
}
