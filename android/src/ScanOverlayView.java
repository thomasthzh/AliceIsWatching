package studio.prism.deck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

// P0-04 Non-polluting Camera2 QR scanner HUD:
// - Draws ONLY outer 24dp perimeter bracket corners outside the unobstructed center window.
// - Center QR net window has Alpha = 0 (ZERO dim scrim, ZERO PorterDuff.Mode.CLEAR, ZERO scan beam).
// - Strictly zero allocation in onDraw(); geometry rebuilt only in onSizeChanged().
public final class ScanOverlayView extends View {
    private static final float OUTER_BAND_DP = 24f;
    private static final float CORNER_ARM_DP = 28f;
    private static final float CORNER_RADIUS_DP = 10f;
    private static final float STROKE_DP = 2.75f;

    private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cornersPath = new Path();
    private final float density;

    public ScanOverlayView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        bracketPaint.setStyle(Paint.Style.STROKE);
        bracketPaint.setStrokeCap(Paint.Cap.ROUND);
        bracketPaint.setStrokeJoin(Paint.Join.ROUND);
        bracketPaint.setStrokeWidth(STROKE_DP * density);
        bracketPaint.setColor(Tokens.SHELL_ACCENT);
        setWillNotDraw(false);
    }

    public void setAccentColor(int color) {
        bracketPaint.setColor(color);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildBrackets(w, h);
    }

    private void rebuildBrackets(int w, int h) {
        cornersPath.reset();
        if (w <= 0 || h <= 0) return;
        float band = OUTER_BAND_DP * density;
        float side = Math.max(48f * density, Math.min(w, h) - band * 2f);
        float left = (w - side) * 0.5f;
        float top = (h - side) * 0.5f;
        float right = left + side;
        float bottom = top + side;
        float arm = Math.min(CORNER_ARM_DP * density, side * 0.25f);
        float r = Math.min(CORNER_RADIUS_DP * density, arm * 0.45f);
        float k = 0.55228475f * r;

        // Top-left outer cubic Bezier bracket
        cornersPath.moveTo(left, top + arm);
        cornersPath.lineTo(left, top + r);
        cornersPath.cubicTo(left, top + r - k, left + r - k, top, left + r, top);
        cornersPath.lineTo(left + arm, top);

        // Top-right outer cubic Bezier bracket
        cornersPath.moveTo(right - arm, top);
        cornersPath.lineTo(right - r, top);
        cornersPath.cubicTo(right - r + k, top, right, top + r - k, right, top + r);
        cornersPath.lineTo(right, top + arm);

        // Bottom-right outer cubic Bezier bracket
        cornersPath.moveTo(right, bottom - arm);
        cornersPath.lineTo(right, bottom - r);
        cornersPath.cubicTo(right, bottom - r + k, right - r + k, bottom, right - r, bottom);
        cornersPath.lineTo(right - arm, bottom);

        // Bottom-left outer cubic Bezier bracket
        cornersPath.moveTo(left + arm, bottom);
        cornersPath.lineTo(left + r, bottom);
        cornersPath.cubicTo(left + r - k, bottom, left, bottom - r + k, left, bottom - r);
        cornersPath.lineTo(left, bottom - arm);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!cornersPath.isEmpty()) {
            canvas.drawPath(cornersPath, bracketPaint);
        }
    }
}
