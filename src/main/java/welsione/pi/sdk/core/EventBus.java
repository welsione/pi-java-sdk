package welsione.pi.sdk.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Simple pub/sub event bus (pi's {@code createEventBus}). */
public final class EventBus {
    private final Map<String, List<Consumer<Object>>> handlers = new LinkedHashMap<>();

    public void emit(String channel, Object data) {
        List<Consumer<Object>> list = handlers.get(channel);
        if (list == null) {
            return;
        }
        for (Consumer<Object> handler : new ArrayList<>(list)) {
            handler.accept(data);
        }
    }

    /** Subscribe to a channel; returns an unsubscribe callback. */
    public Runnable on(String channel, Consumer<Object> handler) {
        List<Consumer<Object>> list = handlers.computeIfAbsent(channel, k -> new ArrayList<>());
        list.add(handler);
        return () -> {
            List<Consumer<Object>> current = handlers.get(channel);
            if (current != null) {
                current.remove(handler);
            }
        };
    }

    public void clear() {
        handlers.clear();
    }

    public static EventBus create() {
        return new EventBus();
    }

    /** Alias matching pi's exported {@code createEventBus}. */
    public static EventBus createEventBus() {
        return new EventBus();
    }
}
