package io.heavyswag.music;

import android.content.Context;
import android.graphics.Path;
import android.graphics.Region;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.TextView;

final class ArtistCreditView extends TextView {
    private final int slop;
    private ClickableSpan pressed;
    private float downX, downY;

    ArtistCreditView(Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                pressed = linkAt(downX, downY);
                return pressed != null;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(event.getX() - downX) > slop || Math.abs(event.getY() - downY) > slop) pressed = null;
                break;
            case MotionEvent.ACTION_UP:
                ClickableSpan link = pressed;
                pressed = null;
                if (link != null && link == linkAt(event.getX(), event.getY())) link.onClick(this);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                pressed = null;
                break;
        }
        return true;
    }

    private ClickableSpan linkAt(float x, float y) {
        Layout layout = getLayout();
        if (layout == null || !(getText() instanceof Spanned)) return null;
        Spanned text = (Spanned) getText();
        int px = (int) Math.floor(x - getTotalPaddingLeft() + getScrollX());
        int py = (int) Math.floor(y - getTotalPaddingTop() + getScrollY());
        if (px < 0 || py < 0 || py >= layout.getHeight()) return null;
        int line = layout.getLineForVertical(py);
        if (px < layout.getLineLeft(line) || px >= layout.getLineRight(line)) return null;
        int start = layout.getLineStart(line);
        int end = layout.getEllipsisCount(line) == 0
            ? layout.getLineVisibleEnd(line) : start + layout.getEllipsisStart(line);
        if (start >= end) return null;
        Region clip = new Region(0, layout.getLineTop(line), layout.getWidth(), layout.getLineBottom(line));
        Region bounds = new Region();
        Path path = new Path();
        for (ClickableSpan span : text.getSpans(start, end, ClickableSpan.class)) {
            int left = Math.max(start, text.getSpanStart(span));
            int right = Math.min(end, text.getSpanEnd(span));
            if (left >= right) continue;
            layout.getSelectionPath(left, right, path);
            bounds.setPath(path, clip);
            if (bounds.contains(px, py)) return span;
        }
        return null;
    }
}
