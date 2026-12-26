package studio.prism.deck;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RoundRectShape;
import android.text.style.ReplacementSpan;

/**
 * Pure-native optical surface craft primitives for AliceIsWatching v2.2 (P0-05 & P0-06).
 *
 * Invariants:
 *  - Every factory returns a FRESH Drawable instance (zero shared mutable Drawables).
 *  - All Paint / RectF / float[] objects are allocated once at construction time (0 B/frame in draw()).
 *  - Physical 1px specular hairline is inset by 0.5f px from outer edge for crisp subpixel rendering.
 *  - True concentric inner corner radius: r_in = clamp(R_out - d, 0, min(w, h) / 2f).
 */
public final class SurfaceCraft {
    public static final int LEVEL_BG = 0;
    public static final int LEVEL_SURFACE = 1;
    public static final int LEVEL_ELEVATED = 2;

    private SurfaceCraft() {}

    /** True concentric inner corner radius clamped to half the minor inner dimension. */
    public static float concentricRadius(float outerRadiusPx, float insetPx, float innerWidthPx, float innerHeightPx) {
        float raw = outerRadiusPx - insetPx;
        float cap = Math.min(innerWidthPx, innerHeightPx) * 0.5f;
        if (cap < 0f) cap = 0f;
        if (raw < 0f) return 0f;
        return Math.min(raw, cap);
    }

    public static float concentricRadius(float outerRadiusPx, float insetPx) {
        return Math.max(0f, outerRadiusPx - insetPx);
    }

    /** L0 / L1 / L2 tonal surface card with outer edge + physical 1px inset-0.5f rim highlight. */
    public static Drawable surfaceDrawable(int level, Tokens.Palette pal, float density, float outerRadiusDp, boolean interactive) {
        Tokens.Palette p = pal != null ? pal : Tokens.SHELL;
        int fill = (level == LEVEL_ELEVATED) ? p.elevated : (level == LEVEL_SURFACE ? p.surface : p.bg);
        int edge = interactive ? p.edgeStrong : p.edge;
        int rim = (level == LEVEL_BG) ? Color.TRANSPARENT : p.rimHighlight;
        float radiusPx = Math.max(0f, outerRadiusDp * density);
        float borderPx = interactive ? Math.max(1f, density) : 1f;
        return new SurfaceCardDrawable(fill, edge, rim, p.focusRing, radiusPx, borderPx, 2f * density, interactive);
    }

    /** Explicit-color surface card with physical 1px hairline rim highlight. */
    public static Drawable card(int fillColor, int borderColor, int rimColor, float radiusPx) {
        return new SurfaceCardDrawable(fillColor, borderColor, rimColor, Color.TRANSPARENT, radiusPx, 1f, 0f, false);
    }

    /** Focusable interactive control card with >=3:1 edgeStrong and 2dp focusRing on focus state. */
    public static Drawable focusableCard(int fillColor, int edgeStrongColor, int rimColor, int focusRingColor,
                                         float radiusPx, float density) {
        return new SurfaceCardDrawable(fillColor, edgeStrongColor, rimColor, focusRingColor,
                radiusPx, Math.max(1f, density), 2f * density, true);
    }

    /** Corner-masked Material RippleDrawable wrapping a fresh surface content drawable. */
    public static Drawable rippleSurface(Drawable content, int rippleColor, float radiusPx) {
        float r = Math.max(0f, radiusPx);
        float[] radii = new float[] { r, r, r, r, r, r, r, r };
        ShapeDrawable mask = new ShapeDrawable(new RoundRectShape(radii, null, null));
        mask.getPaint().setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    /** Active bottom navigation tab pill indicator with physical 1px rim highlight. */
    public static Drawable activeTabPill(int fillColor, int rimColor, float radiusPx) {
        return new SurfaceCardDrawable(fillColor, Color.TRANSPARENT, rimColor, Color.TRANSPARENT,
                radiusPx, 0f, 0f, false);
    }

    /** Codex vertical timeline rail drawable (zero per-draw allocation). */
    public static Drawable timelineRail(int lineColor, int nodeRingColor, int nodeFillColor,
                                        float density, boolean topConnected, boolean bottomConnected) {
        return new TimelineRailDrawable(lineColor, nodeRingColor, nodeFillColor, density, topConnected, bottomConnected);
    }

    /** Fresh per-instance Drawable backed by IconGlyph (zero shared mutable Drawable, zero draw alloc). */
    public static Drawable iconDrawable(String iconName, int primaryColor, int accentColor, int sizePx) {
        return new GlyphDrawable(iconName, primaryColor, accentColor, sizePx);
    }

    public static Drawable iconDrawable(String iconName, int color, int sizePx) {
        return new GlyphDrawable(iconName, color, color, sizePx);
    }

    /** Fresh per-instance Drawable backed by pure-Bezier Marks (vector-only, zero draw alloc). */
    public static Drawable markDrawable(String markName, int sizePx, boolean lightSurface) {
        return new MarkDrawable(markName, sizePx, lightSurface);
    }

    // --- Zero-GC Drawable Implementations ---

    private static final class SurfaceCardDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF fillRect = new RectF();
        private final RectF edgeRect = new RectF();
        private final RectF rimRect = new RectF();
        private final RectF focusRect = new RectF();
        private final float radiusPx;
        private final float borderPx;
        private final float focusWidthPx;
        private final boolean hasEdge;
        private final boolean hasRim;
        private final boolean supportsFocus;
        private boolean focused;

        SurfaceCardDrawable(int fillColor, int borderColor, int rimColor, int focusRingColor,
                            float radiusPx, float borderPx, float focusWidthPx, boolean supportsFocus) {
            this.radiusPx = Math.max(0f, radiusPx);
            this.borderPx = Math.max(0f, borderPx);
            this.focusWidthPx = Math.max(0f, focusWidthPx);
            this.hasEdge = Color.alpha(borderColor) > 0 && this.borderPx > 0f;
            this.hasRim = Color.alpha(rimColor) > 0;
            this.supportsFocus = supportsFocus && Color.alpha(focusRingColor) > 0 && this.focusWidthPx > 0f;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(fillColor);

            edgePaint.setStyle(Paint.Style.STROKE);
            edgePaint.setStrokeWidth(this.borderPx);
            edgePaint.setColor(borderColor);

            // Physical 1px specular hairline strictly inset by 0.5px
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(1f);
            rimPaint.setColor(rimColor);

            focusPaint.setStyle(Paint.Style.STROKE);
            focusPaint.setStrokeWidth(this.focusWidthPx);
            focusPaint.setColor(focusRingColor);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            float l = bounds.left, t = bounds.top, r = bounds.right, b = bounds.bottom;
            fillRect.set(l, t, r, b);

            float halfEdge = borderPx * 0.5f;
            edgeRect.set(l + halfEdge, t + halfEdge, r - halfEdge, b - halfEdge);

            // Inset 0.5px inside the outer stroke for physical 1px inner hairline
            float rimInset = (hasEdge ? borderPx : 0f) + 0.5f;
            rimRect.set(l + rimInset, t + rimInset, r - rimInset, b - rimInset);

            float halfFocus = focusWidthPx * 0.5f;
            focusRect.set(l + halfFocus, t + halfFocus, r - halfFocus, b - halfFocus);
        }

        @Override
        public boolean isStateful() {
            return supportsFocus;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (!supportsFocus) return false;
            boolean nextFocused = false;
            if (state != null) {
                for (int i = 0; i < state.length; i++) {
                    if (state[i] == android.R.attr.state_focused) {
                        nextFocused = true;
                        break;
                    }
                }
            }
            if (nextFocused != focused) {
                focused = nextFocused;
                invalidateSelf();
                return true;
            }
            return false;
        }

        @Override
        public void draw(Canvas canvas) {
            if (fillRect.width() <= 0f || fillRect.height() <= 0f) return;
            float rOuter = Math.min(radiusPx, Math.min(fillRect.width(), fillRect.height()) * 0.5f);
            canvas.drawRoundRect(fillRect, rOuter, rOuter, fillPaint);

            if (hasRim && rimRect.width() > 2f && rimRect.height() > 2f) {
                float rRim = concentricRadius(rOuter, hasEdge ? borderPx + 0.5f : 0.5f, rimRect.width(), rimRect.height());
                canvas.drawRoundRect(rimRect, rRim, rRim, rimPaint);
            }
            if (focused && supportsFocus) {
                float rFocus = concentricRadius(rOuter, focusWidthPx * 0.5f, focusRect.width(), focusRect.height());
                canvas.drawRoundRect(focusRect, rFocus, rFocus, focusPaint);
            } else if (hasEdge) {
                float rEdge = concentricRadius(rOuter, borderPx * 0.5f, edgeRect.width(), edgeRect.height());
                canvas.drawRoundRect(edgeRect, rEdge, rEdge, edgePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class TimelineRailDrawable extends Drawable {
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float nodeRadiusPx;
        private final float nodeCenterYPx;
        private final boolean topConnected;
        private final boolean bottomConnected;

        TimelineRailDrawable(int lineColor, int nodeRingColor, int nodeFillColor,
                             float density, boolean topConnected, boolean bottomConnected) {
            this.topConnected = topConnected;
            this.bottomConnected = bottomConnected;
            this.nodeRadiusPx = 4.5f * density;
            this.nodeCenterYPx = 16f * density;

            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(Math.max(1.5f, 1.5f * density));
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setColor(lineColor);

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(Math.max(1.5f, 1.75f * density));
            ringPaint.setColor(nodeRingColor);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(nodeFillColor);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float cx = b.left + b.width() * 0.5f;
            float cy = Math.min(b.top + nodeCenterYPx, b.top + b.height() * 0.5f);
            float gap = nodeRadiusPx + 2f;
            if (topConnected && cy - gap > b.top) {
                canvas.drawLine(cx, b.top, cx, cy - gap, linePaint);
            }
            if (bottomConnected && cy + gap < b.bottom) {
                canvas.drawLine(cx, cy + gap, cx, b.bottom, linePaint);
            }
            canvas.drawCircle(cx, cy, nodeRadiusPx, fillPaint);
            canvas.drawCircle(cx, cy, nodeRadiusPx, ringPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            linePaint.setAlpha(alpha);
            ringPaint.setAlpha(alpha);
            fillPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            linePaint.setColorFilter(colorFilter);
            ringPaint.setColorFilter(colorFilter);
            fillPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class GlyphDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String iconName;
        private final int primaryColor;
        private final int accentColor;
        private final int sizePx;

        GlyphDrawable(String iconName, int primaryColor, int accentColor, int sizePx) {
            this.iconName = IconGlyph.resolve(iconName);
            this.primaryColor = primaryColor;
            this.accentColor = accentColor;
            this.sizePx = Math.max(1, sizePx);
        }

        @Override
        public int getIntrinsicWidth() { return sizePx; }

        @Override
        public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float side = Math.min(w, h);
            float l = b.left + (w - side) * 0.5f;
            float t = b.top + (h - side) * 0.5f;
            IconGlyph.draw(canvas, paint, iconName, primaryColor, accentColor, l, t, side);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class MarkDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String markName;
        private final int sizePx;
        private final boolean lightSurface;

        MarkDrawable(String markName, int sizePx, boolean lightSurface) {
            this.markName = Marks.canonical(markName);
            this.sizePx = Math.max(1, sizePx);
            this.lightSurface = lightSurface;
        }

        @Override
        public int getIntrinsicWidth() { return sizePx; }

        @Override
        public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float side = Math.min(w, h);
            float l = b.left + (w - side) * 0.5f;
            float t = b.top + (h - side) * 0.5f;
            Marks.draw(canvas, paint, markName, l, t, side, lightSurface);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * P0-03: Zero-allocation custom-drawn Markdown checklist Span replacing Unicode checkboxes.
     * Uses IconGlyph ("check_circle" / "circle_outline") with a private pre-allocated Paint.
     */
    public static final class CheckBoxSpan extends ReplacementSpan {
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean checked;
        private final int color;
        private final int sizePx;
        private final int gapPx;

        public CheckBoxSpan(boolean checked, int color, int sizePx, int gapPx) {
            this.checked = checked;
            this.color = color;
            this.sizePx = Math.max(12, sizePx);
            this.gapPx = Math.max(2, gapPx);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return sizePx + gapPx;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            float centerY = (top + bottom) * 0.5f;
            float iconTop = centerY - sizePx * 0.5f;
            String glyph = checked ? "check_circle" : "circle_outline";
            IconGlyph.draw(canvas, glyphPaint, glyph, color, color, x, iconTop, sizePx);
        }
    }
}
