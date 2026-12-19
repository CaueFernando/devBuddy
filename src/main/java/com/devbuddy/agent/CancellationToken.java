package com.devbuddy.agent;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cooperative cancellation token shared across an agent turn, streaming LLM calls,
 * pending user approvals, and running subprocesses.
 */
public class CancellationToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Runnable> hooks = new CopyOnWriteArrayList<>();

    public boolean isCancelled() {
        return cancelled.get();
    }

    /**
     * Marks this token as cancelled and executes all registered cleanup hooks once.
     */
    public void cancel() {
        if (cancelled.compareAndSet(false, true)) {
            for (Runnable hook : hooks) {
                try {
                    hook.run();
                } catch (Exception ignored) {
                    // Best-effort cleanup on cancellation.
                }
            }
        }
    }

    /**
     * Registers a cleanup callback invoked immediately if already cancelled, or upon cancellation.
     */
    public void onCancel(Runnable hook) {
        if (isCancelled()) {
            try {
                hook.run();
            } catch (Exception ignored) {
                // Best-effort cleanup.
            }
            return;
        }
        hooks.add(hook);
    }

    public void throwIfCancelled() {
        if (isCancelled()) {
            throw new CancellationException("Operation cancelled by user.");
        }
    }

    public static class CancellationException extends RuntimeException {
        public CancellationException(String message) {
            super(message);
        }
    }
}
