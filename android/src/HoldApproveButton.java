package studio.prism.deck;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityManager;

// P0-08 WCAG 2.5.2 High-Risk Release-in-Bounds 800ms Confirmation Button.
// Invariants:
// - Anchored strictly to SystemClock.elapsedRealtime() against server-issued remaining deadline.
// - 800ms full fill enters "松开确认" ready state (amber clipRect progress fill; NEVER green!).
// - Submits ONCE ONLY on in-bounds ACTION_UP after >= 800ms, re-verifying (approvalId, version, permission, deadline).
// - Out-of-bounds slide, multi-touch, focus loss, detach, revoke, or expiry immediately resets to 0.
// - Post-submit enters "待回执" (command-sent), NEVER premature green executed.
// - TalkBack / keyboard users get an equivalent delayed second-confirmation modal bound to the same deadline.
public final class HoldApproveButton extends View {
    public interface CommitListener {
        boolean canCommitNow(String approvalId, String contentVersion);
        void onCommitted(String approvalId, String contentVersion);
    }

    public enum Phase { IDLE, HOLDING, READY_TO_RELEASE, SUBMITTED_PENDING_RECEIPT, EXPIRED }

    // Pure-Java testable state machine (zero Android framework dependencies).
    public static final class HoldStateMachine {
        private final long holdDurationMs;
        private String approvalId = "";
        private String contentVersion = "";
        private long deadlineMonoMs = 0L;
        private int activePointerId = -1;
        private int generation = 0;
        private long pressStartMonoMs = 0L;
        private Phase phase = Phase.IDLE;
        private boolean committed = false;

        public HoldStateMachine(long holdDurationMs) {
            this.holdDurationMs = Math.max(MotionPolicy.SAFETY_HOLD_CONFIRM_MS, holdDurationMs);
        }

        // Binds approval & monotonic deadline. Rebinding same approvalId NEVER extends its deadline!
        public void bind(String approvalId, String contentVersion, long serverRemainingMs, long nowMonoMs) {
            String id = approvalId == null ? "" : approvalId;
            String ver = contentVersion == null ? "" : contentVersion;
            long computedDeadline = nowMonoMs + Math.max(0L, serverRemainingMs);
            if (!id.equals(this.approvalId)) {
                this.approvalId = id;
                this.contentVersion = ver;
                this.deadlineMonoMs = computedDeadline;
                this.committed = false;
                this.generation++;
                this.activePointerId = -1;
                this.phase = serverRemainingMs > 0L ? Phase.IDLE : Phase.EXPIRED;
            } else {
                // Rebind on same approvalId can only tighten deadline, never extend it.
                this.contentVersion = ver;
                this.deadlineMonoMs = Math.min(this.deadlineMonoMs, computedDeadline);
                if (nowMonoMs >= this.deadlineMonoMs && !committed) {
                    cancel();
                    this.phase = Phase.EXPIRED;
                }
            }
        }

        public Phase phase() { return phase; }
        public int generation() { return generation; }
        public String approvalId() { return approvalId; }
        public String contentVersion() { return contentVersion; }
        public long remainingDeadlineMs(long nowMonoMs) { return Math.max(0L, deadlineMonoMs - nowMonoMs); }

        public float progress(long nowMonoMs) {
            if (phase == Phase.SUBMITTED_PENDING_RECEIPT) return 1f;
            if (phase != Phase.HOLDING && phase != Phase.READY_TO_RELEASE) return 0f;
            long elapsed = Math.max(0L, nowMonoMs - pressStartMonoMs);
            return Math.min(1f, (float) elapsed / (float) holdDurationMs);
        }

        public boolean onDown(int pointerId, long nowMonoMs) {
            if (committed || phase == Phase.SUBMITTED_PENDING_RECEIPT) return false;
            if (nowMonoMs >= deadlineMonoMs) {
                phase = Phase.EXPIRED;
                return false;
            }
            if (activePointerId != -1) {
                cancel(); // Multi-touch immediately cancels!
                return false;
            }
            activePointerId = pointerId;
            pressStartMonoMs = nowMonoMs;
            phase = Phase.HOLDING;
            return true;
        }

        public void onPointerDownExtra() {
            // Any second finger cancels immediately (P0-08).
            if (phase == Phase.HOLDING || phase == Phase.READY_TO_RELEASE) {
                cancel();
            }
        }

        public void onMove(int pointerId, boolean insideBounds, long nowMonoMs) {
            if (pointerId != activePointerId) return;
            if (nowMonoMs >= deadlineMonoMs) {
                cancel();
                phase = Phase.EXPIRED;
                return;
            }
            if (!insideBounds) {
                cancel();
                return;
            }
            if (phase == Phase.HOLDING && (nowMonoMs - pressStartMonoMs) >= holdDurationMs) {
                phase = Phase.READY_TO_RELEASE;
            }
        }

        public void onTick(long nowMonoMs) {
            if (committed) return;
            if (nowMonoMs >= deadlineMonoMs) {
                cancel();
                phase = Phase.EXPIRED;
                return;
            }
            if (phase == Phase.HOLDING && (nowMonoMs - pressStartMonoMs) >= holdDurationMs) {
                phase = Phase.READY_TO_RELEASE;
            }
        }

        // WCAG 2.5.2 Release-in-bounds commit: ONLY fires if elapsed >= holdDurationMs AND insideBounds AND permission valid.
        public boolean onUp(int pointerId, boolean insideBounds, long nowMonoMs, boolean permissionValid) {
            if (pointerId != activePointerId || committed) {
                return false;
            }
            long elapsed = nowMonoMs - pressStartMonoMs;
            activePointerId = -1;
            if (!insideBounds || !permissionValid || nowMonoMs >= deadlineMonoMs || elapsed < holdDurationMs) {
                phase = nowMonoMs >= deadlineMonoMs ? Phase.EXPIRED : Phase.IDLE;
                return false;
            }
            committed = true;
            phase = Phase.SUBMITTED_PENDING_RECEIPT;
            return true;
        }

        public boolean commitAccessible(long nowMonoMs, boolean permissionValid) {
            if (committed || !permissionValid || nowMonoMs >= deadlineMonoMs) {
                if (nowMonoMs >= deadlineMonoMs) phase = Phase.EXPIRED;
                return false;
            }
            committed = true;
            activePointerId = -1;
            phase = Phase.SUBMITTED_PENDING_RECEIPT;
            return true;
        }

        public void cancel() {
            if (committed) return;
            activePointerId = -1;
            generation++;
            if (phase != Phase.EXPIRED) phase = Phase.IDLE;
        }
    }

    private final HoldStateMachine fsm = new HoldStateMachine(MotionPolicy.SAFETY_HOLD_CONFIRM_MS);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics cachedFm = new Paint.FontMetrics();
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsRect = new RectF();
    private final Path clipPath = new Path();
    private final float density;
    private final float radiusPx;
    private CommitListener listener;
    private String idleLabel = "长按 0.8s 允许";

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            fsm.onTick(now);
            invalidate();
            if (fsm.phase() == Phase.HOLDING || fsm.phase() == Phase.READY_TO_RELEASE) {
                mainHandler.postDelayed(this, 16L);
            }
        }
    };

    public HoldApproveButton(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.radiusPx = Tokens.RADIUS_MD * density;
        setMinimumHeight(Math.round(Tokens.TOUCH_MIN_DP * density));
        setFocusable(true);
        setClickable(true);

        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(Tokens.SHELL_WARN_BG);

        // Amber fill ONLY — NEVER green before verified execution evidence!
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Tokens.SHELL_WARN);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1f, density));
        borderPaint.setColor(Tokens.SHELL_WARN);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(14f * context.getResources().getDisplayMetrics().scaledDensity);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textPaint.setColor(Tokens.SHELL_INK);

        setContentDescription("高危命令确认按钮，按住 0.8 秒后松开提交，或使用读屏与键盘激活二次确认");
    }

    public void bind(String approvalId, String contentVersion, long serverRemainingMs, CommitListener listener) {
        this.listener = listener;
        fsm.bind(approvalId, contentVersion, serverRemainingMs, SystemClock.elapsedRealtime());
        invalidate();
    }

    public void cancelHold() {
        mainHandler.removeCallbacks(ticker);
        fsm.cancel();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        boundsRect.set(0f, 0f, w, h);
        clipPath.reset();
        clipPath.addRoundRect(boundsRect, radiusPx, radiusPx, Path.Direction.CW);
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHold();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) cancelHold();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        long now = SystemClock.elapsedRealtime();
        int action = event.getActionMasked();
        int idx = event.getActionIndex();
        int pid = event.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (fsm.onDown(pid, now)) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    mainHandler.removeCallbacks(ticker);
                    mainHandler.post(ticker);
                    invalidate();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                fsm.onPointerDownExtra();
                mainHandler.removeCallbacks(ticker);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE: {
                int ptrIndex = event.findPointerIndex(pid);
                if (ptrIndex < 0) ptrIndex = 0;
                boolean inside = isInside(event.getX(ptrIndex), event.getY(ptrIndex));
                fsm.onMove(event.getPointerId(ptrIndex), inside, now);
                if (fsm.phase() == Phase.IDLE || fsm.phase() == Phase.EXPIRED) {
                    mainHandler.removeCallbacks(ticker);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                mainHandler.removeCallbacks(ticker);
                boolean inside = isInside(event.getX(idx), event.getY(idx));
                boolean perm = listener != null && listener.canCommitNow(fsm.approvalId(), fsm.contentVersion());
                if (fsm.onUp(pid, inside, now, perm)) {
                    invalidate();
                    listener.onCommitted(fsm.approvalId(), fsm.contentVersion());
                } else {
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelHold();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        // Accessible TalkBack / keyboard alternative: delayed second confirmation bound to exact approvalId/version/deadline.
        if (fsm.phase() == Phase.SUBMITTED_PENDING_RECEIPT || fsm.phase() == Phase.EXPIRED) return true;
        showAccessibleSecondConfirm();
        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            performClick();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void showAccessibleSecondConfirm() {
        Context ctx = getContext();
        final String targetId = fsm.approvalId();
        final String targetVer = fsm.contentVersion();
        AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle("二次确认高危审批")
                .setMessage("请再次确认放行此高危命令（版本 " + targetVer + "）。确认按钮将在 0.8 秒后启用，提交后进入待回执状态。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认提交（待回执）", (d, w) -> {
                    long now = SystemClock.elapsedRealtime();
                    boolean perm = listener != null && listener.canCommitNow(targetId, targetVer);
                    if (fsm.commitAccessible(now, perm)) {
                        invalidate();
                        listener.onCommitted(targetId, targetVer);
                    }
                }).create();
        dialog.show();
        final View posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setEnabled(false);
            mainHandler.postDelayed(() -> {
                if (dialog.isShowing() && fsm.remainingDeadlineMs(SystemClock.elapsedRealtime()) > 0L) {
                    posBtn.setEnabled(true);
                }
            }, MotionPolicy.safetyHoldDurationMs(ctx));
        }
    }

    private boolean isInside(float x, float y) {
        return x >= 0f && y >= 0f && x <= getWidth() && y <= getHeight();
    }

    private String labelForPhase() {
        switch (fsm.phase()) {
            case HOLDING: return "按住保持…";
            case READY_TO_RELEASE: return "松开确认";
            case SUBMITTED_PENDING_RECEIPT: return "待回执";
            case EXPIRED: return "已过期";
            default: return idleLabel;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        int sc = canvas.save();
        canvas.clipPath(clipPath);
        canvas.drawRect(boundsRect, bgPaint);

        float prog = fsm.progress(SystemClock.elapsedRealtime());
        if (prog > 0f && fsm.phase() != Phase.SUBMITTED_PENDING_RECEIPT) {
            canvas.drawRect(0f, 0f, w * prog, h, fillPaint);
        } else if (fsm.phase() == Phase.SUBMITTED_PENDING_RECEIPT) {
            fillPaint.setColor(Tokens.SHELL_INFO_BG);
            canvas.drawRect(boundsRect, fillPaint);
            fillPaint.setColor(Tokens.SHELL_WARN);
        }
        canvas.restoreToCount(sc);

        canvas.drawRoundRect(boundsRect.left + 0.5f, boundsRect.top + 0.5f,
                boundsRect.right - 0.5f, boundsRect.bottom - 0.5f, radiusPx, radiusPx, borderPaint);

        int textCol = (prog > 0.55f && fsm.phase() != Phase.SUBMITTED_PENDING_RECEIPT)
                ? Tokens.SHELL_BG : Tokens.SHELL_INK;
        textPaint.setColor(textCol);
        String label = labelForPhase();
        textPaint.getFontMetrics(cachedFm);
        float textY = h * 0.5f - (cachedFm.ascent + cachedFm.descent) * 0.5f;
        canvas.drawText(label, w * 0.5f, textY, textPaint);

        // Draw crisp leading icon on left side
        float iconSz = 16f * density;
        String iconName = fsm.phase() == Phase.SUBMITTED_PENDING_RECEIPT ? "send_plane"
                : fsm.phase() == Phase.EXPIRED ? "alert" : "shield_alert";
        IconGlyph.draw(canvas, iconPaint, iconName, textCol, textCol, 12f * density, (h - iconSz) * 0.5f, iconSz);
    }
}
