package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Event stream of one assistant response, ported from pi's {@code AssistantMessageEventStream}.
 *
 * <p>Producers (provider adapters) call {@link #push} as events arrive and {@link #end} when
 * the stream is over. Consumers register with {@link #subscribe} (called on the producing
 * thread) or await {@link #result()} for the final {@link Message.AssistantMessage}.</p>
 *
 * <p>Unlike the TypeScript version this is not an async-iterable; the agent loop consumes
 * events through the subscriber callback, which runs on the thread pushing events.</p>
 */
public final class AssistantMessageEventStream {

    private final List<Consumer<AssistantMessageEvent>> subscribers = new CopyOnWriteArrayList<>();
    private final List<AssistantMessageEvent> history = new ArrayList<>();
    private final CompletableFuture<Message.AssistantMessage> resultFuture = new CompletableFuture<>();
    private final long startedAtMillis = System.currentTimeMillis();
    private final long startedAtNanos = System.nanoTime();
    private volatile boolean done = false;

    /** Emit one event to all subscribers. No-op after {@link #end}. */
    public void push(AssistantMessageEvent event) {
        synchronized (history) {
            if (done) {
                return;
            }
            history.add(event);
            if (event instanceof AssistantMessageEvent.Done doneEvent) {
                time(doneEvent.message());
                resultFuture.complete(doneEvent.message());
            } else if (event instanceof AssistantMessageEvent.Error errorEvent) {
                time(errorEvent.error());
                resultFuture.complete(errorEvent.error());
            }
            for (Consumer<AssistantMessageEvent> subscriber : subscribers) {
                try {
                    subscriber.accept(event);
                } catch (RuntimeException ignored) {
                    // A failing subscriber must not break the stream.
                }
            }
        }
    }

    /** Mark the stream finished, completing {@link #result()} with {@code result} if not already complete. */
    public void end(Message.AssistantMessage result) {
        if (done) {
            return;
        }
        done = true;
        if (result != null) {
            time(result);
            resultFuture.complete(result);
        }
        resultFuture.complete(result);
    }

    /** Mark the stream finished without a final result (the last {@code Done}/{@code Error} event carries it). */
    public void end() {
        end(null);
    }

    /** Factory alias matching pi's {@code createAssistantMessageEventStream}. */
    public static AssistantMessageEventStream create() {
        return new AssistantMessageEventStream();
    }

    public static AssistantMessageEventStream createAssistantMessageEventStream() {
        return new AssistantMessageEventStream();
    }

    /** Register an event consumer; replays events already emitted; returns an unsubscribe function. */
    public Runnable subscribe(Consumer<AssistantMessageEvent> consumer) {
        synchronized (history) {
            for (AssistantMessageEvent past : history) {
                try {
                    consumer.accept(past);
                } catch (RuntimeException ignored) {
                    // A failing subscriber must not break the stream.
                }
            }
            subscribers.add(consumer);
        }
        return () -> subscribers.remove(consumer);
    }

    /** Final assistant message; completes when the stream ends with {@code Done} or {@code Error}. */
    public CompletableFuture<Message.AssistantMessage> result() {
        return resultFuture;
    }

    public boolean isDone() {
        return done;
    }

    /** Block until the stream ends and return the final message. */
    public Message.AssistantMessage awaitResult() {
        try {
            return resultFuture.join();
        } catch (Exception e) {
            throw new RuntimeException("Assistant stream failed", e);
        }
    }

    /** Collect every event into a list (blocking; for tests and simple consumers). */
    public List<AssistantMessageEvent> collectAll() {
        List<AssistantMessageEvent> events = new ArrayList<>();
        CompletableFuture<Void> finished = new CompletableFuture<>();
        Runnable unsubscribe = subscribe(event -> {
            events.add(event);
            if (event instanceof AssistantMessageEvent.Done || event instanceof AssistantMessageEvent.Error) {
                finished.complete(null);
            }
        });
        try {
            finished.join();
        } finally {
            unsubscribe.run();
        }
        return events;
    }

    /** Stamp the final message's duration when the stream saw it start. */
    private void time(Message.AssistantMessage message) {
        if (message == null || message.durationMs != null || message.timestamp < startedAtMillis) {
            return;
        }
        long elapsedMillis = (System.nanoTime() - startedAtNanos) / 1_000_000L;
        message.durationMs = Math.max(0, elapsedMillis);
    }
}