package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Virtual-model helpers ported from pi's {@code core/virtual-models.js}. */
public final class VirtualModels {
    public static final String VIRTUAL_MODEL_API = "pi-virtual";
    public static final String VIRTUAL_MODEL_STATE_ENTRY = "pi.virtual-model-state";
    private static final List<String> THINKING_LEVELS = List.of(
            "off", "minimal", "low", "medium", "high", "xhigh", "max");

    private VirtualModels() {
    }

    public static boolean isVirtualModel(Model model) {
        return model != null && VIRTUAL_MODEL_API.equals(model.api);
    }

    /** Latest successful assistant response (skips error/aborted). */
    public static Message.AssistantMessage findLatestResponse(List<Message> messages) {
        if (messages == null) return null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof Message.AssistantMessage assistant
                    && assistant.stopReason != StopReason.ERROR && assistant.stopReason != StopReason.ABORTED) {
                return assistant;
            }
        }
        return null;
    }

    public record Selection(String provider, String modelId) {
    }

    /** Model selection recorded by a session branch (handles virtual model_change retention). */
    public static Selection getBranchSelection(List<SessionEntry> branch,
                                               java.util.function.BiFunction<String, String, Model> getModel) {
        if (branch == null) return null;
        for (int i = branch.size() - 1; i >= 0; i--) {
            SessionEntry entry = branch.get(i);
            if (entry instanceof SessionEntry.ModelChangeEntry change) {
                return new Selection(change.provider, change.modelId);
            }
            if (entry instanceof SessionEntry.MessageEntry messageEntry
                    && messageEntry.message instanceof Message.AssistantMessage assistant
                    && !VIRTUAL_MODEL_API.equals(assistant.api)) {
                Selection response = new Selection(assistant.provider, assistant.model);
                Selection change = findLastModelChange(branch, i);
                Model changed = change == null ? null : getModel.apply(change.provider(), change.modelId());
                return changed != null && isVirtualModel(changed) ? change : response;
            }
        }
        return null;
    }

    private static Selection findLastModelChange(List<SessionEntry> branch, int before) {
        for (int i = before - 1; i >= 0; i--) {
            SessionEntry entry = branch.get(i);
            if (entry instanceof SessionEntry.ModelChangeEntry change) {
                return new Selection(change.provider, change.modelId);
            }
        }
        return null;
    }

    /** Latest router state stored on a branch for the given virtual model. */
    public static Object getVirtualModelState(List<SessionEntry> branch, String provider, String modelId) {
        if (branch == null) return null;
        for (int i = branch.size() - 1; i >= 0; i--) {
            SessionEntry entry = branch.get(i);
            if (!(entry instanceof SessionEntry.CustomEntry custom)) continue;
            if (!VIRTUAL_MODEL_STATE_ENTRY.equals(custom.customType)) continue;
            JsonNode data = custom.data;
            if (data == null || !data.isObject()) continue;
            if (provider.equals(data.path("provider").asText(null))
                    && modelId.equals(data.path("modelId").asText(null))) {
                JsonNode state = data.get("state");
                return state == null || state.isNull() ? null : Json.toPlain(state);
            }
        }
        return null;
    }

    public record RouteTarget(Model model, String thinkingLevel) {
    }

    public record FailedRoute(Model model, String thinkingLevel, Message.AssistantMessage message) {
    }

    public static final class RouteRequest {
        public Model model;
        public String thinkingLevel;
        public String reason = "direct";
        public RouteTarget previous;
        public FailedRoute failed;
        public Object state;
        public List<Message> messages = List.of();
        public CancellationToken signal;
    }

    public static final class RouteResult {
        public Model model;
        public String thinkingLevel = "off";
        public Object state;

        public static RouteResult of(Model model, String thinkingLevel) {
            RouteResult route = new RouteResult();
            route.model = model;
            route.thinkingLevel = thinkingLevel;
            return route;
        }

        public RouteResult state(Object value) {
            state = value;
            return this;
        }
    }

    @FunctionalInterface
    public interface Router {
        RouteResult route(RouteRequest request) throws Exception;
    }

    public static final class VirtualModelDefinition {
        public String provider;
        public String id;
        public String name;
        public List<String> thinkingLevels;
        public Integer contextWindow;
        public Integer maxTokens;
        public List<String> input;
        public Router route;

        public VirtualModelDefinition provider(String value) { provider = value; return this; }
        public VirtualModelDefinition id(String value) { id = value; return this; }
        public VirtualModelDefinition name(String value) { name = value; return this; }
        public VirtualModelDefinition thinkingLevels(List<String> value) { thinkingLevels = value; return this; }
        public VirtualModelDefinition contextWindow(int value) { contextWindow = value; return this; }
        public VirtualModelDefinition maxTokens(int value) { maxTokens = value; return this; }
        public VirtualModelDefinition input(List<String> value) { input = value; return this; }
        public VirtualModelDefinition route(Router value) { route = value; return this; }
    }

    /** Build the catalog entry for a virtual model (without the router). */
    public static Model createVirtualModel(VirtualModelDefinition definition) {
        List<String> levels = definition.thinkingLevels == null ? List.of("off") : definition.thinkingLevels;
        Model model = new Model();
        model.id = definition.id;
        model.name = definition.name;
        model.api = VIRTUAL_MODEL_API;
        model.provider = definition.provider;
        model.baseUrl = "";
        model.reasoning = levels.stream().anyMatch(level -> !"off".equals(level));
        Map<String, String> thinkingMap = new LinkedHashMap<>();
        for (String level : THINKING_LEVELS) {
            thinkingMap.put(level, levels.contains(level) ? level : null);
        }
        model.thinkingLevelMap = thinkingMap;
        model.input = definition.input == null ? List.of("text", "image") : List.copyOf(definition.input);
        model.output = List.of("text");
        model.cost = new Model.ModelCost(0, 0, 0, 0);
        model.contextWindow = definition.contextWindow == null ? 0 : definition.contextWindow;
        model.maxTokens = definition.maxTokens == null ? 0 : definition.maxTokens;
        return model;
    }
}
