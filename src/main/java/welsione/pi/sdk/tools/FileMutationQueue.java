package welsione.pi.sdk.tools;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** Serializes file mutations per path (pi's {@code withFileMutationQueue}). */
public final class FileMutationQueue {
    private static final Map<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<Void>> TAILS = new ConcurrentHashMap<>();

    private FileMutationQueue() {
    }

    private static String key(Path path) {
        return path == null ? "" : path.toAbsolutePath().normalize().toString();
    }

    public static void run(Path path, Runnable action) {
        ReentrantLock lock = LOCKS.computeIfAbsent(key(path), k -> new ReentrantLock());
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    /** Execute an async operation exclusively for the given path. */
    public static <T> CompletableFuture<T> withFileMutationQueue(Path path, Supplier<CompletableFuture<T>> operation) {
        String k = key(path);
        CompletableFuture<T> result = new CompletableFuture<>();
        CompletableFuture<Void> next;
        synchronized (TAILS) {
            CompletableFuture<Void> previous = TAILS.getOrDefault(k, CompletableFuture.completedFuture(null));
            next = previous.handle((value, error) -> null).thenCompose(ignored -> {
                try {
                    return operation.get().whenComplete((value, error) -> {
                        if (error != null) result.completeExceptionally(error);
                        else result.complete(value);
                    }).thenApply(ignoredValue -> null);
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                    return CompletableFuture.completedFuture(null);
                }
            });
            TAILS.put(k, next);
            next.whenComplete((value, error) -> {
                synchronized (TAILS) {
                    if (TAILS.get(k) == next) TAILS.remove(k);
                }
            });
        }
        return result;
    }
}
