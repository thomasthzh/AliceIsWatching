package studio.prism.deck;

import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import java.util.concurrent.atomic.AtomicBoolean;

// Choreographer-aligned UI commit pump (MASTER_BLUEPRINT_V2 §1.1):
// Coalesces arbitrary SSE delta bursts to at most 1 UI commit per VSync frame.
public final class FramePump {
    private final Runnable onCommit;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean scheduled = new AtomicBoolean(false);
    private volatile boolean stopped = false;

    private final Choreographer.FrameCallback frameCallback;

    public FramePump(Runnable onCommit) {
        this.onCommit = onCommit;
        this.frameCallback = frameTimeNanos -> {
            scheduled.set(false);
            if (!stopped) this.onCommit.run();
        };
    }

    public void requestCommit() {
        if (stopped) return;
        if (!scheduled.compareAndSet(false, true)) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Choreographer.getInstance().postFrameCallback(frameCallback);
        } else {
            main.post(() -> {
                if (!stopped) {
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                } else {
                    scheduled.set(false);
                }
            });
        }
    }

    public void stop() {
        stopped = true;
        scheduled.set(false);
        main.post(() -> {
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback);
            } catch (Throwable ignored) {}
        });
    }
}
