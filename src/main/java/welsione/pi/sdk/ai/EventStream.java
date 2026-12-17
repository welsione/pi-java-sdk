package welsione.pi.sdk.ai;

import java.util.Iterator;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Function;
import java.util.function.Predicate;

/** Generic event stream matching pi-ai's {@code EventStream} (async iterable + result promise). */
public class EventStream<T, R> implements Iterable<T> {
    private static final Object END = new Object();
    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final CompletableFuture<R> resultFuture = new CompletableFuture<>();
    private final Predicate<T> isComplete;
    private final Function<T, R> extractResult;
    protected volatile boolean done;

    public EventStream(Predicate<T> isComplete, Function<T, R> extractResult) {
        this.isComplete = isComplete;
        this.extractResult = extractResult;
    }

    public void push(T event) {
        if (done) return;
        if (isComplete.test(event)) {
            done = true;
            resultFuture.complete(extractResult.apply(event));
        }
        queue.add(event);
    }

    public void end(R result) {
        if (done && result == null) return;
        done = true;
        if (result != null) resultFuture.complete(result);
        queue.add(END);
    }

    public void end() {
        end(null);
    }

    @SuppressWarnings("unchecked")
    @Override
    public Iterator<T> iterator() {
        return new Iterator<>() {
            private T next;
            private boolean finished;

            private void fetch() {
                if (next != null || finished) return;
                try {
                    Object item = queue.take();
                    if (item == END) {
                        finished = true;
                    } else {
                        next = (T) item;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    finished = true;
                }
            }

            @Override
            public boolean hasNext() {
                fetch();
                return next != null;
            }

            @Override
            public T next() {
                fetch();
                if (next == null) throw new java.util.NoSuchElementException();
                T value = next;
                next = null;
                return value;
            }
        };
    }

    public CompletableFuture<R> result() {
        return resultFuture;
    }
}
