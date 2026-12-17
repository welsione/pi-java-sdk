package welsione.pi.sdk.util;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cooperative cancellation signal, the Java equivalent of the DOM/Node
 * {@code AbortController}/{@code AbortSignal} pair used throughout pi.
 *
 * <p>{@link #cancel()} flips the flag once and runs registered callbacks in
 * registration order. Long-running operations poll {@link #isCancelled()} or pass the
 * token into {@link java.net.http.HttpClient} sends via {@code sendAsync(...).orTimeout}
 * style integration in the provider layer.</p>
 */
public final class CancellationToken {

    private static final CancellationToken NEVER = new CancellationToken(false);

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Runnable> callbacks = new CopyOnWriteArrayList<>();
    private final String reason;

    private CancellationToken(boolean unused) {
        this.reason = null;
    }

    private CancellationToken(String reason) {
        this.reason = reason;
    }

    /** Create a fresh, uncancelled token. */
    public static CancellationToken create() {
        return new CancellationToken((String) null);
    }

    /** Create a token that starts cancelled. */
    public static CancellationToken cancelled(String reason) {
        CancellationToken token = new CancellationToken(reason);
        token.cancelled.set(true);
        return token;
    }

    /** Create a token linked to a parent: cancelling the parent cancels this token. */
    public static CancellationToken linkedTo(CancellationToken parent) {
        CancellationToken token = create();
        if (parent.isCancelled()) {
            token.cancel(parent.cancelReason());
        } else {
            parent.onCancel(() -> token.cancel(parent.cancelReason()));
        }
        return token;
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    /** Reason passed to {@link #cancel(String)}, or {@code null}. */
    public String cancelReason() {
        return reason;
    }

    public void cancel() {
        cancel(null);
    }

    public void cancel(String cancelReason) {
        if (cancelled.compareAndSet(false, true)) {
            for (Runnable callback : callbacks) {
                try {
                    callback.run();
                } catch (RuntimeException ignored) {
                    // Listener failures must not break cancellation.
                }
            }
            callbacks.clear();
        }
    }

    /** Register a callback run when the token is cancelled (runs immediately if already cancelled). */
    public void onCancel(Runnable callback) {
        if (cancelled.get()) {
            callback.run();
            return;
        }
        callbacks.add(callback);
        if (cancelled.get()) {
            // Race: cancelled between check and add.
            if (callbacks.remove(callback)) {
                callback.run();
            }
        }
    }

    /** Throw {@link CancelledException} when this token is cancelled. */
    public void throwIfCancelled() {
        if (cancelled.get()) {
            throw new CancelledException(reason == null ? "Operation was cancelled" : reason);
        }
    }

    /** A token that is never cancelled (useful for tests and synchronous helpers). */
    public static CancellationToken never() {
        return NEVER;
    }

    /** Exception thrown by {@link #throwIfCancelled()}. */
    public static class CancelledException extends RuntimeException {
        public CancelledException(String message) {
            super(message);
        }
    }
}