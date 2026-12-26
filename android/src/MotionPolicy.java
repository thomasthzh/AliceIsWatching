package studio.prism.deck;

import android.content.Context;
import android.provider.Settings;

// Unified reduced-motion policy (P0-08, MASTER_BLUEPRINT_V21_NATIVE_ART.md).
// Respects system ANIMATOR_DURATION_SCALE == 0f for decorative transitions,
// but NEVER shortens the mandatory 800ms safety hold confirmation window.
public final class MotionPolicy {
    public static final long SAFETY_HOLD_CONFIRM_MS = 800L;

    private MotionPolicy() {}

    public static boolean isReducedMotion(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.Global.getFloat(
                    ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static long decorativeDurationMs(Context ctx, long normalMs) {
        return isReducedMotion(ctx) ? 0L : Math.max(0L, normalMs);
    }

    // Safety hold timer is strictly invariant under reduced motion (P0-08).
    public static long safetyHoldDurationMs(boolean reducedMotion) {
        return SAFETY_HOLD_CONFIRM_MS;
    }

    public static long safetyHoldDurationMs(Context ctx) {
        return SAFETY_HOLD_CONFIRM_MS;
    }
}
