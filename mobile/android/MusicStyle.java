package io.heavyswag.music;

import android.content.Context;
import android.content.res.ColorStateList;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

final class MusicStyle {
    static final int BG = Color.rgb(17, 16, 24);
    static final int PANEL = Color.rgb(34, 28, 46);
    static final int OUTLINE = 0xff3b314b;
    static final int ACTIVE_SURFACE = 0xff39294f;
    static final int TEXT = Color.rgb(251, 248, 255);
    static final int MUTED = Color.rgb(185, 174, 200);
    static final int VIOLET = Color.rgb(192, 154, 255);
    static final int INK = Color.rgb(30, 16, 46);

    static int dp(Context context, float number) {
        return (int) (context.getResources().getDisplayMetrics().density * number + .5f);
    }

    static void enter(View view, int horizontal, int vertical) {
        view.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(1);
            view.setTranslationX(0);
            view.setTranslationY(0);
            return;
        }
        view.setAlpha(.76f);
        view.setTranslationX(dp(view.getContext(), Math.abs(horizontal)) * Integer.signum(horizontal));
        view.setTranslationY(dp(view.getContext(), Math.abs(vertical)) * Integer.signum(vertical));
        view.animate().alpha(1).translationX(0).translationY(0).setDuration(190).start();
    }

    static GradientDrawable surface(Context context, int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(context, radius));
        drawable.setColor(color);
        return drawable;
    }

    static RippleDrawable ripple(Context context, int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x35ffffff), surface(context, color, radius),
            surface(context, Color.WHITE, radius));
    }

    static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String name;
        private int color;
        private boolean filled;
        private final int size;

        Icon(Context context, String name, int color, int size) {
            super(context);
            this.name = name;
            this.color = color;
            this.size = size;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void style(String name, int color, boolean filled) {
            this.name = name;
            this.color = color;
            this.filled = filled;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float extent = dp(getContext(), size);
            canvas.save();
            canvas.translate((getWidth() - extent) / 2, (getHeight() - extent) / 2);
            canvas.scale(extent / 24, extent / 24);
            paint.setColor(color);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            switch (name) {
                case "wave":
                    line(canvas, 3, 9, 3, 15);
                    line(canvas, 7.5f, 5, 7.5f, 19);
                    line(canvas, 12, 7.5f, 12, 16.5f);
                    line(canvas, 16.5f, 5, 16.5f, 19);
                    line(canvas, 21, 9, 21, 15);
                    break;
                case "settings":
                    line(canvas, 4, 6, 20, 6);
                    line(canvas, 4, 12, 20, 12);
                    line(canvas, 4, 18, 20, 18);
                    line(canvas, 9, 3, 9, 9);
                    line(canvas, 15, 9, 15, 15);
                    line(canvas, 8, 15, 8, 21);
                    break;
                case "home":
                    line(canvas, 3, 11, 12, 3, 21, 11, 21, 21, 15, 21, 15, 15, 9, 15, 9, 21, 3, 21, 3, 11);
                    break;
                case "search":
                    canvas.drawCircle(10.5f, 10.5f, 6.3f, paint);
                    line(canvas, 15.5f, 15.5f, 21, 21);
                    break;
                case "library":
                    line(canvas, 4, 5, 4, 20);
                    line(canvas, 10, 5, 10, 20);
                    line(canvas, 15, 5, 20, 20);
                    break;
                case "user":
                    canvas.drawCircle(12, 7.5f, 3.1f, paint);
                    canvas.drawArc(4, 13, 20, 26, 194, 152, false, paint);
                    break;
                case "close":
                    line(canvas, 6, 6, 18, 18);
                    line(canvas, 18, 6, 6, 18);
                    break;
                case "chevron":
                    line(canvas, 9, 5, 16, 12, 9, 19);
                    break;
                case "download":
                    line(canvas, 12, 3, 12, 15, 17, 10);
                    line(canvas, 7, 10, 12, 15);
                    line(canvas, 4, 16, 4, 21, 20, 21, 20, 16);
                    break;
                case "eye":
                case "eye-off":
                    Path eye = new Path();
                    eye.moveTo(2, 12);
                    eye.quadTo(12, -1, 22, 12);
                    eye.quadTo(12, 25, 2, 12);
                    canvas.drawPath(eye, paint);
                    canvas.drawCircle(12, 12, 2.6f, paint);
                    if (name.equals("eye-off")) line(canvas, 4, 4, 20, 20);
                    break;
                case "play":
                case "next":
                    paint.setStyle(Paint.Style.FILL);
                    line(canvas, 7, 4.5f, 19, 12, 7, 19.5f, 7, 4.5f);
                    if (name.equals("next")) canvas.drawRect(19.5f, 5, 21.5f, 19, paint);
                    break;
                case "previous":
                    paint.setStyle(Paint.Style.FILL);
                    line(canvas, 17, 4.5f, 5, 12, 17, 19.5f, 17, 4.5f);
                    canvas.drawRect(2.5f, 5, 4.5f, 19, paint);
                    break;
                case "pause":
                    paint.setStrokeWidth(3.5f);
                    line(canvas, 8, 6, 8, 18);
                    line(canvas, 16, 6, 16, 18);
                    break;
                case "heart":
                    if (filled) paint.setStyle(Paint.Style.FILL);
                    Path heart = new Path();
                    heart.moveTo(12, 21);
                    heart.cubicTo(9, 18, 3, 14, 3, 9);
                    heart.cubicTo(3, 4, 9, 3, 12, 7);
                    heart.cubicTo(15, 3, 21, 4, 21, 9);
                    heart.cubicTo(21, 14, 15, 18, 12, 21);
                    canvas.drawPath(heart, paint);
                    break;
                case "dots":
                    paint.setStyle(Paint.Style.FILL);
                    for (int x = 5; x <= 19; x += 7) canvas.drawCircle(x, 12, 1.5f, paint);
                    break;
                case "queue":
                    for (int y = 5; y <= 19; y += 7) line(canvas, 3, y, y == 19 ? 14 : 21, y);
                    break;
                case "down":
                    line(canvas, 5, 9, 12, 16, 19, 9);
                    break;
                case "up":
                    line(canvas, 5, 15, 12, 8, 19, 15);
                    break;
                case "back":
                    line(canvas, 14, 5, 7, 12, 14, 19);
                    break;
                case "shuffle":
                    line(canvas, 3, 6, 7, 6, 16, 18, 21, 18, 18, 15);
                    line(canvas, 18, 21, 21, 18);
                    line(canvas, 3, 18, 7, 18, 10, 14);
                    line(canvas, 14, 9, 16, 6, 21, 6, 18, 3);
                    line(canvas, 18, 9, 21, 6);
                    break;
                case "repeat":
                    line(canvas, 17, 3, 21, 7, 17, 11);
                    line(canvas, 21, 7, 6, 7, 3, 10, 3, 13);
                    line(canvas, 7, 21, 3, 17, 7, 13);
                    line(canvas, 3, 17, 18, 17, 21, 14, 21, 11);
                    if (filled) line(canvas, 10, 11, 12, 9, 12, 15);
                    break;
                case "plus":
                    line(canvas, 5, 12, 19, 12);
                    line(canvas, 12, 5, 12, 19);
                    break;
                case "refresh":
                    canvas.drawArc(4, 4, 20, 20, -42, 295, false, paint);
                    line(canvas, 20, 3, 20, 9, 14, 9);
                    break;
                case "history":
                    canvas.drawArc(3, 3, 21, 21, 213, 300, false, paint);
                    line(canvas, 3, 6, 3, 12, 9, 12);
                    line(canvas, 12, 7, 12, 12, 15, 14);
                    break;
            }
            canvas.restore();
        }

        private void line(Canvas canvas, float... coordinates) {
            Path path = new Path();
            path.moveTo(coordinates[0], coordinates[1]);
            for (int index = 2; index < coordinates.length; index += 2)
                path.lineTo(coordinates[index], coordinates[index + 1]);
            canvas.drawPath(path, paint);
        }
    }

    static final class WaveArt extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path ribbon = new Path();
        private final android.graphics.Rect visibleRect = new android.graphics.Rect();
        private Shader background, light, center;
        private boolean playing;
        private float phase = .28f;

        WaveArt(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setPlaying(boolean playing) {
            if (this.playing == playing) return;
            this.playing = playing;
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            if (w <= 0 || h <= 0) return;
            Matrix ellipse = new Matrix();
            ellipse.setScale(w * .50f, h * .50f);
            ellipse.postTranslate(w / 2f, h / 2f);
            background = new RadialGradient(0, 0, 1,
                new int[]{0xff3b2156, 0xff22152e, BG, BG}, new float[]{0, .48f, .99f, 1}, Shader.TileMode.CLAMP);
            background.setLocalMatrix(ellipse);
            Shader color = new LinearGradient(0, h * .9f, w, h * .14f,
                new int[]{0xff6132c9, 0xffa05bff, 0xffdeb5ff, 0xffa55dfb, 0xff6347cc},
                new float[]{0f, .31f, .53f, .76f, 1f}, Shader.TileMode.CLAMP);
            Shader attenuation = new RadialGradient(0, 0, 1,
                new int[]{0xffffffff, 0xffffffff, 0x75ffffff, 0x13ffffff, 0x00ffffff},
                new float[]{0, .55f, .83f, .95f, 1}, Shader.TileMode.CLAMP);
            attenuation.setLocalMatrix(ellipse);
            light = new ComposeShader(color, attenuation, PorterDuff.Mode.DST_IN);
            center = new RadialGradient(w / 2f, h / 2f, Math.min(w, h) * .49f,
                new int[]{0xef160b24, 0xaa160b24, 0x00160b24}, new float[]{0f, .4f, 1f}, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (background == null) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
            paint.setShader(background);
            canvas.drawRect(0, 0, w, h, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setShader(light);
            float stretch = Math.max(1.05f, w / h * .96f);
            for (int index = 0; index < 14; index++) {
                float distance = (index + phase % 1) / 14;
                float radius = .10f + distance * .72f;
                ribbon.rewind();
                for (int point = 0; point < 88; point++) {
                    double angle = point * Math.PI * 2 / 88;
                    double shape = 1 + .105 * Math.sin(3 * angle + radius * .75 - phase * 1.88)
                        + .062 * Math.sin(5 * angle - radius * .92 + phase * 2.64);
                    float x = w / 2f + (float)(Math.cos(angle) * radius * h * stretch * shape);
                    float y = h / 2f + (float)(Math.sin(angle) * radius * h * shape);
                    if (point == 0) ribbon.moveTo(x, y);
                    else ribbon.lineTo(x, y);
                }
                ribbon.close();
                int alpha = (int)(220 * Math.sin(distance * Math.PI));
                paint.setStrokeWidth(dp(getContext(), 7));
                paint.setAlpha(alpha / 5);
                canvas.drawPath(ribbon, paint);
                paint.setStrokeWidth(dp(getContext(), 1.25f));
                paint.setAlpha(alpha);
                canvas.drawPath(ribbon, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
            paint.setShader(center);
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            if (playing && getWindowVisibility() == VISIBLE && getGlobalVisibleRect(visibleRect)
                    && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                phase += .024f;
                postInvalidateDelayed(36);
            }
        }
    }
}
