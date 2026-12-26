package studio.prism.deck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-native, strictly zero-allocation editorial vector illustrations & evidence topology views (v2.2 Masterpiece Polish).
 *
 * Strictly obeys 02-native-illustrations-craft.md:
 *  - Unified geometry: s = min(w, h), centered square origin (ox, oy), NO Canvas.scale() so 1f physical px hairlines stay razor sharp.
 *  - Observatory palette: N=#091125, B=#354C75, I=#92BEFF, W=#ECF6FF, V=#AE9DFF.
 *  - ZERO allocations (Paint / Path / RectF / Shader / float[] / boxing / iterators) inside onDraw().
 *  - All geometry, Path.op(DIFFERENCE), trigonometric tick arrays, and RadialGradients prebuilt strictly in ctor / onSizeChanged().
 *  - NetworkTopologyView strictly follows P0-07 honest evidence (solid edge ONLY for LIVE, gap for OFFLINE, || for FROZEN, none for UNKNOWN).
 */
public final class NativeArt {
    private static final int COL_N = 0xFF091125;
    private static final int COL_B = 0xFF354C75;
    private static final int COL_I = 0xFF92BEFF;
    private static final int COL_W = 0xFFECF6FF;
    private static final int COL_V = 0xFFAE9DFF;

    private NativeArt() {}

    private static int withAlpha255(int rgb, int a) {
        return ((a & 0xFF) << 24) | (rgb & 0x00FFFFFF);
    }

    /** 1. HeroObservatoryView: Atmospheric radial nebula, dual orbital arcs + 51 radial ticks, 6 curated stars, Alice A-crest. */
    public static final class HeroObservatoryView extends View {
        private static final float[] STAR_NX = { 0.08f, 0.18f, 0.32f, 0.67f, 0.84f, 0.94f };
        private static final float[] STAR_NY = { 0.25f, 0.78f, 0.24f, 0.70f, 0.12f, 0.64f };

        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nebulaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crestFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crestStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint monogramPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final RectF orbitInnerRect = new RectF();
        private final RectF orbitOuterRect = new RectF();
        private final RectF crestArcRect = new RectF();
        private final Path monogramPath = new Path();
        private final float[] tickPts = new float[51 * 4];
        private final float[] starX = new float[6];
        private final float[] starY = new float[6];
        private final float[] starR = new float[6];

        private Tokens.Palette palette = Tokens.SHELL;
        private Shader nebulaShader;
        private float ox, oy, side, cx, cy, crestR;

        public HeroObservatoryView(Context context) {
            super(context);
            bgPaint.setStyle(Paint.Style.FILL);
            nebulaPaint.setStyle(Paint.Style.FILL);

            orbitPaint.setStyle(Paint.Style.STROKE);
            orbitPaint.setStrokeCap(Paint.Cap.ROUND);
            orbitPaint.setStrokeJoin(Paint.Join.ROUND);

            tickPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStrokeWidth(1f); // physical 1px hairline
            tickPaint.setStrokeCap(Paint.Cap.ROUND);

            starPaint.setStyle(Paint.Style.FILL);

            crestFillPaint.setStyle(Paint.Style.FILL);
            crestStrokePaint.setStyle(Paint.Style.STROKE);
            crestStrokePaint.setStrokeCap(Paint.Cap.ROUND);

            specularPaint.setStyle(Paint.Style.STROKE);
            specularPaint.setStrokeWidth(1f); // physical 1px top-left specular arc
            specularPaint.setStrokeCap(Paint.Cap.ROUND);

            monogramPaint.setStyle(Paint.Style.STROKE);
            monogramPaint.setStrokeCap(Paint.Cap.ROUND);
            monogramPaint.setStrokeJoin(Paint.Join.ROUND);

            applyColors();
        }

        public void setPalette(Tokens.Palette pal) {
            this.palette = pal != null ? pal : Tokens.SHELL;
            applyColors();
            rebuildGeometry(getWidth(), getHeight());
            invalidate();
        }

        private void applyColors() {
            bgPaint.setColor(COL_N);
            orbitPaint.setColor(withAlpha255(COL_I, 100));
            tickPaint.setColor(withAlpha255(COL_I, 170));
            starPaint.setColor(withAlpha255(COL_W, 180));
            crestFillPaint.setColor(COL_B);
            crestStrokePaint.setColor(COL_I);
            specularPaint.setColor(withAlpha255(COL_W, 230));
            monogramPaint.setColor(COL_W);
        }

        private void rebuildGeometry(int w, int h) {
            if (w <= 0 || h <= 0) {
                nebulaShader = null;
                side = 0f;
                return;
            }
            side = Math.min(w, h);
            ox = (w - side) * 0.5f;
            oy = (h - side) * 0.5f;
            cx = ox + 0.50f * side;
            cy = oy + 0.50f * side;

            float nx = ox + 0.56f * side;
            float ny = oy + 0.42f * side;
            float nr = Math.max(1f, 0.74f * side);
            nebulaShader = new RadialGradient(
                    nx, ny, nr,
                    new int[] { withAlpha255(COL_V, 96), withAlpha255(COL_B, 110), withAlpha255(COL_B, 0) },
                    new float[] { 0f, 0.48f, 1f },
                    Shader.TileMode.CLAMP);
            nebulaPaint.setShader(nebulaShader);

            float defaultStroke = Math.max(1f, 0.006f * side);
            orbitPaint.setStrokeWidth(defaultStroke);
            crestStrokePaint.setStrokeWidth(defaultStroke);
            monogramPaint.setStrokeWidth(Math.max(1.5f, 0.026f * side));

            float rIn = 0.32f * side;
            float rOut = 0.39f * side;
            orbitInnerRect.set(cx - rIn, cy - rIn, cx + rIn, cy + rIn);
            orbitOuterRect.set(cx - rOut, cy - rOut, cx + rOut, cy + rOut);

            for (int i = 0; i <= 50; i++) {
                double rad = Math.toRadians(120.0 + 6.0 * i);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                float len = (i % 5 == 0) ? (0.032f * side) : (0.012f * side);
                int base = i * 4;
                tickPts[base] = cx + rOut * cos;
                tickPts[base + 1] = cy + rOut * sin;
                tickPts[base + 2] = cx + (rOut + len) * cos;
                tickPts[base + 3] = cy + (rOut + len) * sin;
            }

            for (int i = 0; i < 6; i++) {
                starX[i] = ox + STAR_NX[i] * side;
                starY[i] = oy + STAR_NY[i] * side;
                starR[i] = ((i & 1) == 0 ? 0.003f : 0.006f) * side;
            }

            crestR = 0.20f * side;
            float specR = Math.max(1f, crestR - 0.5f);
            crestArcRect.set(cx - specR, cy - specR, cx + specR, cy + specR);

            monogramPath.reset();
            monogramPath.moveTo(ox + 0.41f * side, oy + 0.59f * side);
            monogramPath.lineTo(ox + 0.50f * side, oy + 0.38f * side);
            monogramPath.lineTo(ox + 0.59f * side, oy + 0.59f * side);
            monogramPath.moveTo(ox + 0.44f * side, oy + 0.52f * side);
            monogramPath.lineTo(ox + 0.56f * side, oy + 0.52f * side);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildGeometry(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (side <= 0f) return;
            canvas.drawRect(0f, 0f, getWidth(), getHeight(), bgPaint);
            if (nebulaShader != null) {
                canvas.drawRect(0f, 0f, getWidth(), getHeight(), nebulaPaint);
            }
            canvas.drawArc(orbitInnerRect, 120f, 300f, false, orbitPaint);
            canvas.drawArc(orbitOuterRect, 120f, 300f, false, orbitPaint);
            canvas.drawLines(tickPts, tickPaint);
            for (int i = 0; i < 6; i++) {
                canvas.drawCircle(starX[i], starY[i], starR[i], starPaint);
            }
            canvas.drawCircle(cx, cy, crestR, crestFillPaint);
            canvas.drawCircle(cx, cy, crestR, crestStrokePaint);
            canvas.drawArc(crestArcRect, 210f, 120f, false, specularPaint);
            canvas.drawPath(monogramPath, monogramPaint);
        }
    }

    /** 2. FirstRunPairIllusView: Isometric Phone <-> Broken Dual Rail + Violet Padlock <-> Isometric Desktop. */
    public static final class FirstRunPairIllusView extends View {
        private final EmptyStateIllusView delegate;

        public FirstRunPairIllusView(Context context) {
            super(context);
            delegate = new EmptyStateIllusView(context, EmptyStateIllusView.Kind.FIRST_PAIR);
        }

        public void setPalette(Tokens.Palette pal) {
            delegate.setPalette(pal);
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            delegate.rebuildForSize(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            delegate.drawCurrent(canvas);
        }
    }

    /** 3. NetworkTopologyView: Evidence-driven fleet topology diagram (P0-07 honest state edges). */
    public static final class NetworkTopologyView extends View {
        public enum State { LIVE, OFFLINE, FROZEN, UNKNOWN }

        public static final class Node {
            public final String id;
            public final String alias;
            public final String os;
            public final State state;
            public Node(String id, String alias, String os, State state) {
                this.id = id != null ? id : "";
                this.alias = alias != null ? alias : "";
                this.os = os != null ? os : "";
                this.state = state != null ? state : State.UNKNOWN;
            }
        }

        private static final int MAX_NODES = 6;
        private final List<Node> nodes = new ArrayList<>();
        private final float[] nodeX = new float[MAX_NODES];
        private final float[] nodeY = new float[MAX_NODES];
        private final Paint orbitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hubFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hubRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nodeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint solidEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint brokenEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint frozenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint unknownRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect orbitDash = new DashPathEffect(new float[] { 4f, 5f }, 0f);
        private final DashPathEffect unknownDash = new DashPathEffect(new float[] { 3f, 3f }, 0f);
        private Tokens.Palette palette = Tokens.SHELL;

        public NetworkTopologyView(Context context) {
            super(context);
            orbitPaint.setStyle(Paint.Style.STROKE);
            orbitPaint.setStrokeWidth(1.2f);
            orbitPaint.setPathEffect(orbitDash);

            hubFillPaint.setStyle(Paint.Style.FILL);
            hubRingPaint.setStyle(Paint.Style.STROKE);
            hubRingPaint.setStrokeWidth(2.0f);

            nodeFillPaint.setStyle(Paint.Style.FILL);

            solidEdgePaint.setStyle(Paint.Style.STROKE);
            solidEdgePaint.setStrokeWidth(2.0f);
            solidEdgePaint.setStrokeCap(Paint.Cap.ROUND);

            brokenEdgePaint.setStyle(Paint.Style.STROKE);
            brokenEdgePaint.setStrokeWidth(1.75f);
            brokenEdgePaint.setStrokeCap(Paint.Cap.ROUND);

            frozenPaint.setStyle(Paint.Style.STROKE);
            frozenPaint.setStrokeWidth(1.85f);
            frozenPaint.setStrokeCap(Paint.Cap.ROUND);

            unknownRingPaint.setStyle(Paint.Style.STROKE);
            unknownRingPaint.setStrokeWidth(1.5f);
            unknownRingPaint.setPathEffect(unknownDash);

            applyPalette();
        }

        public void setPalette(Tokens.Palette pal) {
            this.palette = pal != null ? pal : Tokens.SHELL;
            applyPalette();
            invalidate();
        }

        public void setNodes(List<Node> list) {
            nodes.clear();
            if (list != null) {
                int cap = Math.min(list.size(), MAX_NODES);
                for (int i = 0; i < cap; i++) {
                    if (list.get(i) != null) nodes.add(list.get(i));
                }
            }
            recomputePositions();
            invalidate();
        }

        private void applyPalette() {
            orbitPaint.setColor(palette.edge);
            hubFillPaint.setColor(palette.elevated);
            hubRingPaint.setColor(palette.accent);
            nodeFillPaint.setColor(palette.surface);
            solidEdgePaint.setColor(palette.info);
            brokenEdgePaint.setColor(palette.muted);
            frozenPaint.setColor(palette.danger);
            unknownRingPaint.setColor(palette.muted);
        }

        private void recomputePositions() {
            int n = nodes.size();
            if (n == 0) return;
            float cx = 140f, cy = 66f, rx = 98f, ry = 42f;
            for (int i = 0; i < n; i++) {
                double angle = -Math.PI * 0.5 + (2.0 * Math.PI * i) / n;
                if (n == 2) angle = (i == 0) ? Math.PI : 0.0;
                nodeX[i] = cx + (float) (Math.cos(angle) * rx);
                nodeY[i] = cy + (float) (Math.sin(angle) * ry);
            }
        }

        private static String osIconName(String os) {
            if (os == null) return "os_unknown";
            String k = os.trim().toLowerCase(java.util.Locale.ROOT);
            if (k.startsWith("win")) return "os_win";
            if (k.startsWith("mac") || k.startsWith("darwin")) return "os_mac";
            if (k.startsWith("lin")) return "os_lin";
            if (k.startsWith("and")) return "os_android";
            return "os_unknown";
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w / 280f, h / 132f);
            float ox = (w - 280f * s) * 0.5f;
            float oy = (h - 132f * s) * 0.5f;

            int sc = canvas.save();
            canvas.translate(ox, oy);
            canvas.scale(s, s);

            float cx = 140f, cy = 66f;
            canvas.drawCircle(cx, cy, 48f, orbitPaint);

            int n = nodes.size();
            for (int i = 0; i < n; i++) {
                Node nd = nodes.get(i);
                float nx = nodeX[i], ny = nodeY[i];
                float dx = nx - cx, dy = ny - cy;
                float dist = (float) Math.hypot(dx, dy);
                if (dist > 1f) {
                    float ux = dx / dist, uy = dy / dist;
                    float x0 = cx + ux * 20f, y0 = cy + uy * 20f;
                    float x1 = nx - ux * 14f, y1 = ny - uy * 14f;
                    if (nd.state == State.LIVE) {
                        canvas.drawLine(x0, y0, x1, y1, solidEdgePaint);
                    } else if (nd.state == State.OFFLINE) {
                        float mx1 = x0 + (x1 - x0) * 0.36f;
                        float my1 = y0 + (y1 - y0) * 0.36f;
                        float mx2 = x0 + (x1 - x0) * 0.64f;
                        float my2 = y0 + (y1 - y0) * 0.64f;
                        canvas.drawLine(x0, y0, mx1, my1, brokenEdgePaint);
                        canvas.drawLine(mx2, my2, x1, y1, brokenEdgePaint);
                    } else if (nd.state == State.FROZEN) {
                        float mx = (x0 + x1) * 0.5f;
                        float my = (y0 + y1) * 0.5f;
                        float px = -uy * 6f, py = ux * 6f;
                        float g = 3.5f;
                        canvas.drawLine(mx - ux * g - px, my - uy * g - py, mx - ux * g + px, my - uy * g + py, frozenPaint);
                        canvas.drawLine(mx + ux * g - px, my + uy * g - py, mx + ux * g + px, my + uy * g + py, frozenPaint);
                    }
                }

                canvas.drawCircle(nx, ny, 13f, nodeFillPaint);
                if (nd.state == State.LIVE) {
                    canvas.drawCircle(nx, ny, 13f, solidEdgePaint);
                } else if (nd.state == State.FROZEN) {
                    canvas.drawCircle(nx, ny, 13f, frozenPaint);
                } else if (nd.state == State.OFFLINE) {
                    canvas.drawCircle(nx, ny, 13f, brokenEdgePaint);
                } else {
                    canvas.drawCircle(nx, ny, 13f, unknownRingPaint);
                }
                int iconCol = (nd.state == State.LIVE) ? palette.info
                        : (nd.state == State.FROZEN ? palette.danger : palette.muted);
                IconGlyph.draw(canvas, glyphPaint, osIconName(nd.os), iconCol, iconCol, nx - 7f, ny - 7f, 14f);
            }

            canvas.drawCircle(cx, cy, 18f, hubFillPaint);
            canvas.drawCircle(cx, cy, 18f, hubRingPaint);
            Marks.draw(canvas, markPaint, "alice", cx - 12f, cy - 12f, 24f, palette.light);

            canvas.restoreToCount(sc);
        }
    }

    /** 4. EmptyStateIllusView: 4 bespoke multi-layer scenes per 02-native-illustrations-craft.md (strictly 0 B/frame in onDraw). */
    public static final class EmptyStateIllusView extends View {
        public enum Kind { EMPTY_SESSIONS, OFFLINE_SLEEP, FIRST_PAIR, TRUST_FROZEN }

        private static final float[] CONST_X = { 0.21f, 0.35f, 0.51f, 0.72f };
        private static final float[] CONST_Y = { 0.19f, 0.11f, 0.21f, 0.14f };

        private Kind kind;
        private Tokens.Palette palette = Tokens.SHELL;
        private float ox, oy, side;

        // Shared pre-allocated Paints (zero allocation in onDraw)
        private final Paint pFill1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pFill2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pFill3 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStroke1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStroke2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStroke3 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStarHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pStarFill = new Paint(Paint.ANTI_ALIAS_FLAG);

        // EMPTY_SESSIONS prebuilt geometry
        private final RectF card0 = new RectF();
        private final RectF card1 = new RectF();
        private final RectF card2 = new RectF();
        private float cardRadius;
        private final Path constellationLine = new Path();
        private final Path sparklePath = new Path();
        private final Shader[] nodeHalos = new Shader[4];
        private final float[] nodeCx = new float[4];
        private final float[] nodeCy = new float[4];
        private float haloR;

        // OFFLINE_SLEEP prebuilt geometry
        private final Path tripodPath = new Path();
        private final Path dishPath = new Path();
        private final Path brokenArcsPath = new Path();
        private final Path sleepZPath = new Path();
        private float dishCx, dishCy, feedX, feedY, feedR;

        // FIRST_PAIR prebuilt geometry
        private final Path phoneDepthPath = new Path();
        private final Path phoneFacePath = new Path();
        private final Path deskDepthPath = new Path();
        private final Path deskFacePath = new Path();
        private final Path railsPath = new Path();
        private final RectF shackleRect = new RectF();
        private final RectF lockBodyRect = new RectF();
        private float lockCornerR, keyholeX, keyholeY, keyholeR;

        // TRUST_FROZEN prebuilt geometry (true Path.op DIFFERENCE negative transparency)
        private final Path shieldOutlinePath = new Path();
        private final Path dualGatePath = new Path();
        private final Path scratchA = new Path();
        private final Path scratchB = new Path();
        private final Path scratchC = new Path();

        public EmptyStateIllusView(Context context) {
            this(context, Kind.EMPTY_SESSIONS);
        }

        public EmptyStateIllusView(Context context, Kind kind) {
            super(context);
            this.kind = kind != null ? kind : Kind.EMPTY_SESSIONS;
            pFill1.setStyle(Paint.Style.FILL);
            pFill2.setStyle(Paint.Style.FILL);
            pFill3.setStyle(Paint.Style.FILL);
            pStarHalo.setStyle(Paint.Style.FILL);
            pStarFill.setStyle(Paint.Style.FILL);

            pStroke1.setStyle(Paint.Style.STROKE);
            pStroke1.setStrokeCap(Paint.Cap.ROUND);
            pStroke1.setStrokeJoin(Paint.Join.ROUND);

            pStroke2.setStyle(Paint.Style.STROKE);
            pStroke2.setStrokeCap(Paint.Cap.ROUND);
            pStroke2.setStrokeJoin(Paint.Join.ROUND);

            pStroke3.setStyle(Paint.Style.STROKE);
            pStroke3.setStrokeCap(Paint.Cap.ROUND);
            pStroke3.setStrokeJoin(Paint.Join.ROUND);
        }

        public void setKind(Kind kind) {
            this.kind = kind != null ? kind : Kind.EMPTY_SESSIONS;
            rebuildForSize(getWidth(), getHeight());
            invalidate();
        }

        public void setPalette(Tokens.Palette pal) {
            this.palette = pal != null ? pal : Tokens.SHELL;
            rebuildForSize(getWidth(), getHeight());
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildForSize(w, h);
        }

        void rebuildForSize(int w, int h) {
            if (w <= 0 || h <= 0) {
                side = 0f;
                return;
            }
            side = Math.min(w, h);
            ox = (w - side) * 0.5f;
            oy = (h - side) * 0.5f;
            float swDefault = Math.max(1f, 0.006f * side);

            if (kind == Kind.EMPTY_SESSIONS) {
                pFill1.setColor(withAlpha255(COL_B, 90));
                pFill2.setColor(withAlpha255(COL_B, 160));
                pFill3.setColor(COL_B);
                pStroke1.setColor(withAlpha255(COL_I, 110));
                pStroke1.setStrokeWidth(swDefault);
                pStroke2.setColor(withAlpha255(COL_I, 90));
                pStroke2.setStrokeWidth(Math.max(1.5f, 0.018f * side));
                pStroke3.setColor(withAlpha255(COL_I, 95));
                pStroke3.setStrokeWidth(swDefault);
                pStarFill.setColor(withAlpha255(COL_W, 210));

                cardRadius = 0.05f * side;
                card0.set(ox + 0.18f * side, oy + 0.28f * side, ox + 0.72f * side, oy + 0.61f * side);
                card1.set(ox + 0.23f * side, oy + 0.34f * side, ox + 0.77f * side, oy + 0.67f * side);
                card2.set(ox + 0.28f * side, oy + 0.40f * side, ox + 0.82f * side, oy + 0.73f * side);

                constellationLine.reset();
                sparklePath.reset();
                haloR = 0.055f * side;
                float rOuter = 0.032f * side;
                float rInner = 0.007f * side;
                for (int i = 0; i < 4; i++) {
                    float nx = ox + CONST_X[i] * side;
                    float ny = oy + CONST_Y[i] * side;
                    nodeCx[i] = nx;
                    nodeCy[i] = ny;
                    if (i == 0) constellationLine.moveTo(nx, ny);
                    else constellationLine.lineTo(nx, ny);
                    nodeHalos[i] = new RadialGradient(
                            nx, ny, Math.max(1f, haloR),
                            new int[] { withAlpha255(COL_V, 90), withAlpha255(COL_V, 0) },
                            new float[] { 0f, 1f },
                            Shader.TileMode.CLAMP);
                    for (int k = 0; k < 8; k++) {
                        double ang = Math.toRadians(k * 45.0);
                        float rr = ((k & 1) == 0) ? rOuter : rInner;
                        float sx = nx + (float) (Math.cos(ang) * rr);
                        float sy = ny + (float) (Math.sin(ang) * rr);
                        if (k == 0) sparklePath.moveTo(sx, sy);
                        else sparklePath.lineTo(sx, sy);
                    }
                    sparklePath.close();
                }
            } else if (kind == Kind.OFFLINE_SLEEP) {
                pFill1.setColor(COL_B);
                pFill2.setColor(COL_I);
                pStroke1.setColor(COL_I);
                pStroke1.setStrokeWidth(swDefault);
                pStroke2.setColor(COL_I);
                pStroke2.setStrokeWidth(Math.max(1.2f, 0.012f * side));
                pStroke3.setColor(withAlpha255(COL_I, 95));
                pStroke3.setStrokeWidth(swDefault);
                pStarFill.setColor(withAlpha255(COL_I, 140));
                pStarFill.setStyle(Paint.Style.STROKE);
                pStarFill.setStrokeWidth(Math.max(1.2f, 0.012f * side));
                pStarFill.setStrokeCap(Paint.Cap.ROUND);
                pStarFill.setStrokeJoin(Paint.Join.ROUND);

                tripodPath.reset();
                tripodPath.moveTo(ox + 0.34f * side, oy + 0.74f * side);
                tripodPath.lineTo(ox + 0.43f * side, oy + 0.55f * side);
                tripodPath.lineTo(ox + 0.52f * side, oy + 0.74f * side);
                tripodPath.close();

                dishCx = ox + 0.43f * side;
                dishCy = oy + 0.40f * side;
                float dishR = 0.23f * side;
                dishPath.reset();
                card0.set(dishCx - dishR, dishCy - dishR, dishCx + dishR, dishCy + dishR);
                dishPath.addArc(card0, 30f, 180f);
                dishPath.close();

                feedX = ox + 0.50f * side;
                feedY = oy + 0.28f * side;
                feedR = 0.018f * side;

                brokenArcsPath.reset();
                float r1 = 0.12f * side;
                card1.set(feedX - r1, feedY - r1, feedX + r1, feedY + r1);
                brokenArcsPath.addArc(card1, 264f, 26f);
                brokenArcsPath.addArc(card1, 306f, 26f);
                float r2 = 0.19f * side;
                card2.set(feedX - r2, feedY - r2, feedX + r2, feedY + r2);
                brokenArcsPath.addArc(card2, 264f, 26f);
                brokenArcsPath.addArc(card2, 306f, 26f);

                sleepZPath.reset();
                sleepZPath.moveTo(ox + 0.18f * side, oy + 0.16f * side);
                sleepZPath.lineTo(ox + 0.25f * side, oy + 0.16f * side);
                sleepZPath.lineTo(ox + 0.18f * side, oy + 0.23f * side);
                sleepZPath.lineTo(ox + 0.25f * side, oy + 0.23f * side);
            } else if (kind == Kind.FIRST_PAIR) {
                pStarFill.setStyle(Paint.Style.FILL);
                pFill1.setColor(COL_B);
                pFill2.setColor(COL_N);
                pFill3.setColor(COL_V);
                pStroke1.setColor(COL_I);
                pStroke1.setStrokeWidth(swDefault);
                pStroke2.setColor(withAlpha255(COL_I, 130));
                pStroke2.setStrokeWidth(Math.max(1f, 0.009f * side));
                pStroke3.setColor(COL_V);
                pStroke3.setStrokeWidth(Math.max(1.4f, 0.014f * side));
                pStarHalo.setColor(COL_B);
                pStarHalo.setStyle(Paint.Style.STROKE);
                pStarHalo.setStrokeWidth(Math.max(2f, 0.028f * side));
                pStarHalo.setStrokeCap(Paint.Cap.ROUND);

                float dy = 0.024f * side;
                buildIsoQuad(phoneFacePath, 0.08f, 0.37f, 0.28f, 0.27f, 0.28f, 0.65f, 0.08f, 0.75f, 0f);
                buildIsoQuad(phoneDepthPath, 0.08f, 0.37f, 0.28f, 0.27f, 0.28f, 0.65f, 0.08f, 0.75f, dy);

                buildIsoQuad(deskFacePath, 0.64f, 0.25f, 0.94f, 0.40f, 0.94f, 0.72f, 0.64f, 0.57f, 0f);
                buildIsoQuad(deskDepthPath, 0.64f, 0.25f, 0.94f, 0.40f, 0.94f, 0.72f, 0.64f, 0.57f, dy);

                railsPath.reset();
                float yTop = oy + 0.47f * side;
                float yBot = oy + 0.53f * side;
                railsPath.moveTo(ox + 0.28f * side, yTop); railsPath.lineTo(ox + 0.39f * side, yTop);
                railsPath.moveTo(ox + 0.53f * side, yTop); railsPath.lineTo(ox + 0.64f * side, yTop);
                railsPath.moveTo(ox + 0.28f * side, yBot); railsPath.lineTo(ox + 0.39f * side, yBot);
                railsPath.moveTo(ox + 0.53f * side, yBot); railsPath.lineTo(ox + 0.64f * side, yBot);

                float shCx = ox + 0.46f * side;
                float shCy = oy + 0.475f * side;
                float shR = 0.028f * side;
                shackleRect.set(shCx - shR, shCy - shR, shCx + shR, shCy + shR);
                lockBodyRect.set(ox + 0.415f * side, oy + 0.475f * side, ox + 0.505f * side, oy + 0.55f * side);
                lockCornerR = 0.012f * side;
                keyholeX = ox + 0.46f * side;
                keyholeY = oy + 0.51f * side;
                keyholeR = 0.009f * side;
            } else {
                // TRUST_FROZEN: Dual-gate shield via true Path.op(DIFFERENCE) negative transparency
                pFill1.setColor(withAlpha255(COL_I, 160));
                pStroke1.setColor(COL_V);
                pStroke1.setStrokeWidth(Math.max(1.4f, 0.012f * side));

                shieldOutlinePath.reset();
                shieldOutlinePath.moveTo(ox + 0.50f * side, oy + 0.12f * side);
                shieldOutlinePath.lineTo(ox + 0.80f * side, oy + 0.25f * side);
                shieldOutlinePath.lineTo(ox + 0.80f * side, oy + 0.48f * side);
                shieldOutlinePath.quadTo(ox + 0.80f * side, oy + 0.72f * side, ox + 0.50f * side, oy + 0.88f * side);
                shieldOutlinePath.quadTo(ox + 0.20f * side, oy + 0.72f * side, ox + 0.20f * side, oy + 0.48f * side);
                shieldOutlinePath.lineTo(ox + 0.20f * side, oy + 0.25f * side);
                shieldOutlinePath.close();

                dualGatePath.set(shieldOutlinePath);

                // Vertical through-seam (x = 0.49 .. 0.51)
                scratchA.reset();
                scratchA.addRect(ox + 0.49f * side, oy + 0.10f * side, ox + 0.51f * side, oy + 0.90f * side, Path.Direction.CW);
                dualGatePath.op(scratchA, Path.Op.DIFFERENCE);

                // Left broken key bow: ring(0.36, 0.46, 0.075/0.033) UNION rect(0.42, 0.44, 0.47, 0.48)
                scratchA.reset();
                scratchA.addCircle(ox + 0.36f * side, oy + 0.46f * side, 0.075f * side, Path.Direction.CW);
                scratchB.reset();
                scratchB.addCircle(ox + 0.36f * side, oy + 0.46f * side, 0.033f * side, Path.Direction.CW);
                scratchA.op(scratchB, Path.Op.DIFFERENCE);
                scratchC.reset();
                scratchC.addRect(ox + 0.42f * side, oy + 0.44f * side, ox + 0.47f * side, oy + 0.48f * side, Path.Direction.CW);
                scratchA.op(scratchC, Path.Op.UNION);
                dualGatePath.op(scratchA, Path.Op.DIFFERENCE);

                // Right broken key bit polygon
                scratchA.reset();
                scratchA.moveTo(ox + 0.53f * side, oy + 0.44f * side);
                scratchA.lineTo(ox + 0.69f * side, oy + 0.44f * side);
                scratchA.lineTo(ox + 0.69f * side, oy + 0.54f * side);
                scratchA.lineTo(ox + 0.65f * side, oy + 0.54f * side);
                scratchA.lineTo(ox + 0.65f * side, oy + 0.48f * side);
                scratchA.lineTo(ox + 0.53f * side, oy + 0.48f * side);
                scratchA.lineTo(ox + 0.55f * side, oy + 0.46f * side);
                scratchA.close();
                dualGatePath.op(scratchA, Path.Op.DIFFERENCE);
            }
        }

        private void buildIsoQuad(Path dst, float x0, float y0, float x1, float y1,
                                  float x2, float y2, float x3, float y3, float dyPx) {
            dst.reset();
            dst.moveTo(ox + x0 * side, oy + y0 * side + dyPx);
            dst.lineTo(ox + x1 * side, oy + y1 * side + dyPx);
            dst.lineTo(ox + x2 * side, oy + y2 * side + dyPx);
            dst.lineTo(ox + x3 * side, oy + y3 * side + dyPx);
            dst.close();
        }

        void drawCurrent(Canvas canvas) {
            if (side <= 0f) return;
            if (kind == Kind.EMPTY_SESSIONS) {
                canvas.drawRoundRect(card0, cardRadius, cardRadius, pFill1);
                canvas.drawRoundRect(card0, cardRadius, cardRadius, pStroke1);
                canvas.drawRoundRect(card1, cardRadius, cardRadius, pFill2);
                canvas.drawRoundRect(card1, cardRadius, cardRadius, pStroke1);
                canvas.drawRoundRect(card2, cardRadius, cardRadius, pFill3);
                canvas.drawRoundRect(card2, cardRadius, cardRadius, pStroke1);
                canvas.drawLine(ox + 0.34f * side, oy + 0.48f * side, ox + 0.51f * side, oy + 0.48f * side, pStroke2);

                canvas.drawPath(constellationLine, pStroke3);
                for (int i = 0; i < 4; i++) {
                    pStarHalo.setShader(nodeHalos[i]);
                    canvas.drawCircle(nodeCx[i], nodeCy[i], haloR, pStarHalo);
                }
                pStarHalo.setShader(null);
                canvas.drawPath(sparklePath, pStarFill);
            } else if (kind == Kind.OFFLINE_SLEEP) {
                canvas.drawPath(tripodPath, pFill1);
                canvas.drawPath(dishPath, pFill1);
                canvas.drawPath(dishPath, pStroke1);
                canvas.drawLine(dishCx, dishCy, feedX, feedY, pStroke2);
                canvas.drawCircle(feedX, feedY, feedR, pFill2);
                canvas.drawPath(brokenArcsPath, pStroke3);
                canvas.drawPath(sleepZPath, pStarFill);
            } else if (kind == Kind.FIRST_PAIR) {
                canvas.drawLine(ox + 0.79f * side, oy + 0.65f * side, ox + 0.79f * side, oy + 0.76f * side, pStarHalo);
                canvas.drawPath(phoneDepthPath, pFill1);
                canvas.drawPath(phoneFacePath, pFill2);
                canvas.drawPath(phoneFacePath, pStroke1);

                canvas.drawPath(deskDepthPath, pFill1);
                canvas.drawPath(deskFacePath, pFill2);
                canvas.drawPath(deskFacePath, pStroke1);

                canvas.drawPath(railsPath, pStroke2);
                canvas.drawArc(shackleRect, 180f, 180f, false, pStroke3);
                canvas.drawRoundRect(lockBodyRect, lockCornerR, lockCornerR, pFill3);
                canvas.drawCircle(keyholeX, keyholeY, keyholeR, pFill2);
            } else {
                canvas.drawPath(dualGatePath, pFill1);
                canvas.drawPath(shieldOutlinePath, pStroke1);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            drawCurrent(canvas);
        }
    }
}
