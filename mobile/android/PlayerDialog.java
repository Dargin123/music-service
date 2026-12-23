package io.heavyswag.music;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

import static io.heavyswag.music.MusicStyle.dp;
import static io.heavyswag.music.MusicStyle.enter;

final class PlayerDialog extends Dialog {
    private enum Drag { NONE, COVER, DOWN }

    private final int slop;
    private final int[] location = new int[2];
    private ScrollView scroll;
    private View cover, seek;
    private Runnable next, previous;
    private float startX, startY;
    private boolean fromCover, canDismiss, closing;
    private Drag drag = Drag.NONE;

    PlayerDialog(Context context) {
        super(context);
        slop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), dp(context, 14));
    }

    void gestures(ScrollView scroll, View cover, View seek, Runnable next, Runnable previous) {
        this.scroll = scroll;
        this.cover = cover;
        this.seek = seek;
        this.next = next;
        this.previous = previous;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (scroll == null) return super.dispatchTouchEvent(event);
        if (closing) return true;
        int action = event.getActionMasked();
        float x = event.getRawX(), y = event.getRawY();
        if (action == MotionEvent.ACTION_DOWN) {
            startX = x;
            startY = y;
            drag = Drag.NONE;
            fromCover = contains(cover, x, y);
            canDismiss = scroll.getScrollY() == 0 && !contains(seek, x, y);
            return super.dispatchTouchEvent(event);
        }
        float dx = x - startX, dy = y - startY;
        if (action == MotionEvent.ACTION_MOVE && drag == Drag.NONE && event.getPointerCount() == 1) {
            if (fromCover && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.25f) drag = Drag.COVER;
            else if (canDismiss && dy > slop && dy > Math.abs(dx) * 1.25f) drag = Drag.DOWN;
            if (drag != Drag.NONE) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                cover.animate().cancel();
                scroll.animate().cancel();
            }
        }
        if (drag == Drag.NONE) return super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_MOVE) {
            if (drag == Drag.COVER) cover.setTranslationX(dx * .35f);
            else {
                scroll.setTranslationY(Math.max(0, dy * .73f));
                scroll.setAlpha(Math.max(.65f, 1 - dy / Math.max(1, scroll.getHeight())));
            }
        } else if (action == MotionEvent.ACTION_UP) {
            if (drag == Drag.DOWN && dy >= dp(getContext(), 72)) collapse();
            else if (drag == Drag.COVER && Math.abs(dx) >= dp(getContext(), 56)) {
                if (dx < 0) next.run();
                else previous.run();
                enter(cover, dx < 0 ? 22 : -22, 0);
            } else resetDrag();
            drag = Drag.NONE;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            resetDrag();
            drag = Drag.NONE;
        }
        return true;
    }

    private boolean contains(View view, float x, float y) {
        view.getLocationOnScreen(location);
        return view.isShown() && x >= location[0] && x < location[0] + view.getWidth()
            && y >= location[1] && y < location[1] + view.getHeight();
    }

    private void resetDrag() {
        cover.animate().translationX(0).setDuration(150).start();
        scroll.animate().translationY(0).alpha(1).setDuration(150).start();
    }

    void collapse() {
        if (closing) return;
        closing = true;
        if (scroll == null || !ValueAnimator.areAnimatorsEnabled()) dismiss();
        else scroll.animate().translationY(Math.max(scroll.getTranslationY() + dp(getContext(), 92), dp(getContext(), 130)))
            .alpha(0).setDuration(165).withEndAction(this::dismiss).start();
    }

    @Override public void onBackPressed() { collapse(); }
}
