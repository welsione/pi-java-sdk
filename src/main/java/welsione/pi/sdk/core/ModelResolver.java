package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.Thinking;
import welsione.pi.sdk.cli.Args;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Model resolution, scoping, and initial selection, ported from pi's {@code core/model-resolver.ts}. */
public final class ModelResolver {
    /** Default chat model IDs for providers with built-in chat models. */
    public static final Map<String, String> DEFAULT_MODEL_PER_PROVIDER = Map.ofEntries(
            Map.entry("amazon-bedrock", "us.anthropic.claude-opus-5-5"),
            Map.entry("ant-ling", "Ling-3.1-flash"),
            Map.entry("anthropic", "claude-opus-5-5"),
            Map.entry("openai", "gpt-6.2-sol"),
            Map.entry("azure", "gpt-6.2-sol"),
            Map.entry("openai-codex", "gpt-6.2-sol"),
            Map.entry("radius", "deepseek-v4.1-flash"),
            Map.entry("nvidia", "nvidia/nemotron-3.5-super-vl-120b-a12b"),
            Map.entry("deepseek", "deepseek-v4-pro"),
            Map.entry("google", "gemini-4-argon"),
            Map.entry("google-vertex", "gemini-4-argon"),
            Map.entry("google-ai-ultra", "gemini-4-hydrogen"),
            Map.entry("github-copilot", "gpt-6.1-sol"),
            Map.entry("openrouter", "moonshotai/kimi-k2.7-code"),
            Map.entry("vercel-ai-gateway", "zai/glm-5.3"),
            Map.entry("xai", "grok-4.7"),
            Map.entry("groq", "openai/gpt-oss-120b"),
            Map.entry("cerebras", "gpt-oss-120b"),
            Map.entry("zai", "glm-5.3"),
            Map.entry("zai-coding-cn", "glm-5.3"),
            Map.entry("mistral", "mistral-medium-latest"),
            Map.entry("minimax", "MiniMax-M3"),
            Map.entry("minimax-cn", "MiniMax-M3"),
            Map.entry("moonshotai", "kimi-k2.7-code"),
            Map.entry("moonshotai-cn", "kimi-k2.7-code"),
            Map.entry("huggingface", "moonshotai/Kimi-K2.7-Code"),
            Map.entry("fireworks", "accounts/fireworks/models/kimi-k3"),
            Map.entry("together", "moonshotai/Kimi-K3"),
            Map.entry("baseten", "zai-org/GLM-5.3"),
            Map.entry("opencode", "kimi-k3.1-pro"),
            Map.entry("opencode-go", "kimi-k3.1-pro"),
            Map.entry("kimi-coding", "kimi-for-coding"),
            Map.entry("meta", "muse-spark-1.3"),
            Map.entry("cloudflare-workers-ai", "@cf/zai-org/glm-5.3"),
            Map.entry("cloudflare-ai-gateway", "workers-ai/@cf/zai-org/glm-5.3"),
            Map.entry("qwen-token-plan", "qwen3.8-max"),
            Map.entry("qwen-token-plan-cn", "qwen3.8-max"),
            Map.entry("qwen-token-plan-individual", "qwen3.8-max"),
            Map.entry("qwen-token-plan-individual-cn", "qwen3.8-max"),
            Map.entry("xiaomi", "mimo-v2.6-pro"),
            Map.entry("xiaomi-token-plan-cn", "mimo-v2.6-pro"),
            Map.entry("xiaomi-token-plan-ams", "mimo-v2.6-pro"),
            Map.entry("xiaomi-token-plan-sgp", "mimo-v2.6-pro"));

    private ModelResolver() {
    }

    private record ThinkingSplit(String base, String thinkingLevel) {
    }

    private record ProviderSplit(String provider, String modelText) {
    }

    public static final class Request {
        public String text;
        public String provider;
        /** "strict", "lenient", or "none". */
        public String thinkingSuffix = "lenient";
        public boolean fuzzy = true;

        public Request(String text) {
            this.text = text;
        }

        public Request text(String value) { text = value; return this; }
        public Request provider(String value) { provider = value; return this; }
        public Request thinkingSuffix(String value) { thinkingSuffix = value; return this; }
        public Request fuzzy(boolean value) { fuzzy = value; return this; }
    }

    public static final class Target {
        public String provider;
        public List<Model> providerModels;
        public String modelText;
        public String modelId;
        public String thinkingLevel;
    }

    public static final class ResolvedReference {
        public String status; // resolved | ambiguous | not-found
        public Model model;
        public String thinkingLevel;
        public String warning;
        public List<Model> candidates;
        public int usableCount;
        public Target target;
    }

    public interface Usable {
        boolean test(String provider);
    }

    private static ThinkingSplit splitThinkingSuffix(String text) {
        int colon = text.lastIndexOf(':');
        if (colon < 0) return null;
        String suffix = text.substring(colon + 1);
        if (!Args.isValidThinkingLevel(suffix)) return null;
        return new ThinkingSplit(text.substring(0, colon), suffix);
    }

    private static ProviderSplit splitProviderPrefix(String text, List<Model> models) {
        String lower = text.toLowerCase(Locale.ROOT);
        ProviderSplit best = null;
        for (Model model : models) {
            String provider = model.provider;
            if (provider == null) continue;
            String prefix = provider.trim().toLowerCase(Locale.ROOT);
            if (prefix.isEmpty() || (best != null && best.provider().length() >= provider.length())) continue;
            int slash = lower.indexOf('/', prefix.length());
            if (slash < 0 || !lower.substring(0, slash).trim().equals(prefix)) continue;
            String modelText = text.substring(slash + 1).trim();
            if (!modelText.isEmpty()) best = new ProviderSplit(provider, modelText);
        }
        return best;
    }

    public static ResolvedReference resolveModelReference(Request request, List<Model> models, Usable usable) {
        ResolvedReference result = new ResolvedReference();
        String text = request.text == null ? "" : request.text.trim();
        if (text.isEmpty()) {
            result.status = "not-found";
            return result;
        }
        String constraint = request.provider == null ? null : request.provider.toLowerCase(Locale.ROOT);
        List<Model> pool = new ArrayList<>();
        for (Model model : models) {
            if (constraint == null || (model.provider != null && model.provider.toLowerCase(Locale.ROOT).equals(constraint))) {
                pool.add(model);
            }
        }
        ResolvedReference direct = resolveText(text, request, pool, usable);
        if (!"not-found".equals(direct.status)) return direct;
        ProviderSplit split = splitProviderPrefix(text, pool);
        Model anchor = constraint != null && !pool.isEmpty() ? pool.get(0)
                : split == null ? null : pool.stream().filter(m -> split.provider().equals(m.provider)).findFirst().orElse(null);
        if (anchor == null) return direct;
        String modelText = split != null ? split.modelText() : text;
        ThinkingSplit suffix = "none".equals(request.thinkingSuffix) ? null : splitThinkingSuffix(modelText);
        Target target = new Target();
        target.provider = anchor.provider;
        target.providerModels = new ArrayList<>();
        target.providerModels.add(anchor);
        for (Model candidate : pool) {
            if (anchor.provider.equals(candidate.provider) && candidate != anchor) target.providerModels.add(candidate);
        }
        target.modelText = modelText;
        target.modelId = suffix != null ? suffix.base() : modelText;
        target.thinkingLevel = suffix != null ? suffix.thinkingLevel() : null;
        result.status = "not-found";
        result.target = target;
        return result;
    }

    private static ResolvedReference resolveText(String text, Request request, List<Model> pool, Usable usable) {
        ResolvedReference ref = selectReference(text, pool, request.fuzzy, usable);
        if (ref != null) return ref;
        if (request.fuzzy) {
            List<Model> matches = fuzzyMatches(text, pool);
            if (!matches.isEmpty()) {
                Model best = bestFuzzyMatch(matches);
                if (best != null) {
                    ResolvedReference result = new ResolvedReference();
                    result.status = "resolved";
                    result.model = best;
                    return result;
                }
            }
        }
        if ("none".equals(request.thinkingSuffix)) {
            ResolvedReference result = new ResolvedReference();
            result.status = "not-found";
            return result;
        }
        ThinkingSplit thinking = splitThinkingSuffix(text);
        if (thinking != null) {
            ResolvedReference inner = resolveText(thinking.base(), request, pool, usable);
            if (!"not-found".equals(inner.status) && inner.warning == null) {
                inner.thinkingLevel = thinking.thinkingLevel();
            }
            return inner;
        }
        if ("strict".equals(request.thinkingSuffix)) {
            ResolvedReference result = new ResolvedReference();
            result.status = "not-found";
            return result;
        }
        int colon = text.lastIndexOf(':');
        if (colon < 0) {
            ResolvedReference result = new ResolvedReference();
            result.status = "not-found";
            return result;
        }
        ResolvedReference inner = resolveText(text.substring(0, colon), request, pool, usable);
        if ("not-found".equals(inner.status)) return inner;
        inner.thinkingLevel = null;
        inner.warning = "Invalid thinking level \"" + text.substring(colon + 1) + "\" in pattern \"" + text + "\". Using default instead.";
        return inner;
    }

    private static ResolvedReference selectReference(String text, List<Model> pool, boolean fuzzy, Usable usable) {
        String lowerText = text.toLowerCase(Locale.ROOT);
        List<Model> raw = pool.stream().filter(m -> m.id != null && m.id.toLowerCase(Locale.ROOT).equals(lowerText)).toList();
        ProviderSplit split = splitProviderPrefix(text, pool);
        Model named = null;
        if (split != null) {
            List<Model> providerModels = pool.stream().filter(m -> split.provider().equals(m.provider)).toList();
            String lowerModelText = split.modelText().toLowerCase(Locale.ROOT);
            named = providerModels.stream().filter(m -> m.id.toLowerCase(Locale.ROOT).equals(lowerModelText)).findFirst().orElse(null);
            if (named == null) {
                named = raw.stream().filter(m -> split.provider().equals(m.provider)).findFirst().orElse(null);
            }
            if (named == null && fuzzy) {
                named = bestFuzzyMatch(fuzzyMatches(split.modelText(), providerModels));
            }
        }
        Model namedFinal = named;
        List<Model> others = raw.stream().filter(m -> m != namedFinal).toList();
        List<Model> candidates = new ArrayList<>();
        if (named != null) candidates.add(named);
        candidates.addAll(others);
        if (candidates.isEmpty()) return null;
        Set<String> providers = new LinkedHashSet<>();
        for (Model candidate : candidates) providers.add(candidate.provider);
        if (providers.size() == 1) {
            ResolvedReference result = new ResolvedReference();
            result.status = "resolved";
            result.model = candidates.get(0);
            return result;
        }
        if (named != null && usable.test(named.provider)) {
            ResolvedReference result = new ResolvedReference();
            result.status = "resolved";
            result.model = named;
            return result;
        }
        List<Model> usableOthers = others.stream().filter(m -> usable.test(m.provider)).toList();
        if (usableOthers.size() == 1) {
            ResolvedReference result = new ResolvedReference();
            result.status = "resolved";
            result.model = usableOthers.get(0);
            return result;
        }
        if (usableOthers.isEmpty() && named != null) {
            ResolvedReference result = new ResolvedReference();
            result.status = "resolved";
            result.model = named;
            return result;
        }
        ResolvedReference result = new ResolvedReference();
        result.status = "ambiguous";
        result.candidates = candidates;
        result.usableCount = usableOthers.size();
        return result;
    }

    private static List<Model> fuzzyMatches(String text, List<Model> models) {
        String lower = text.toLowerCase(Locale.ROOT);
        List<Model> matches = new ArrayList<>();
        for (Model model : models) {
            if (model.id != null && model.id.toLowerCase(Locale.ROOT).contains(lower)) matches.add(model);
            else if (model.name != null && model.name.toLowerCase(Locale.ROOT).contains(lower)) matches.add(model);
        }
        return matches;
    }

    private static Model bestFuzzyMatch(List<Model> matches) {
        if (matches == null || matches.isEmpty()) return null;
        int lowestRank = matches.stream().mapToInt(m -> m.rank == null ? 0 : m.rank).min().orElse(0);
        List<Model> ranked = matches.stream().filter(m -> (m.rank == null ? 0 : m.rank) == lowestRank).toList();
        List<Model> aliases = ranked.stream().filter(m -> isAlias(m.id)).toList();
        List<Model> pool = aliases.isEmpty() ? ranked : aliases;
        return pool.stream().max((a, b) -> b.id.compareTo(a.id)).orElse(null);
    }

    private static boolean isAlias(String id) {
        return id != null && (id.endsWith("-latest") || !id.matches(".*-\\d{8}$"));
    }

    /** Exact {@code provider/id} or bare id lookup without thinking suffixes or fuzzy matching. */
    public static Model findExactModelReferenceMatch(String modelReference, List<Model> models) {
        ResolvedReference result = resolveModelReference(
                new Request(modelReference).thinkingSuffix("none").fuzzy(false), models, provider -> true);
        return "resolved".equals(result.status) ? result.model : null;
    }

    public static final class ScopeDiagnostic {
        public String type;
        public String code;
        public String message;
        public String pattern;

        public ScopeDiagnostic(String type, String code, String message, String pattern) {
            this.type = type;
            this.code = code;
            this.message = message;
            this.pattern = pattern;
        }
    }

    public record ScopedModelResult(List<ScopedModel> scopedModels, List<ScopeDiagnostic> diagnostics) {
    }

    public static ScopedModelResult resolveModelScopeFromModels(List<String> patterns, List<Model> models) {
        List<ScopedModel> scoped = new ArrayList<>();
        List<ScopeDiagnostic> diagnostics = new ArrayList<>();
        for (String pattern : patterns) {
            if (pattern.contains("*") || pattern.contains("?") || pattern.contains("[")) {
                ThinkingSplit thinking = splitThinkingSuffix(pattern);
                String globPattern = thinking != null ? thinking.base() : pattern;
                String thinkingLevel = thinking != null ? thinking.thinkingLevel() : null;
                ResolvedReference exact = resolveModelReference(
                        new Request(globPattern).thinkingSuffix("none").fuzzy(false), models, p -> true);
                List<Model> matches = new ArrayList<>();
                if ("resolved".equals(exact.status)) {
                    matches.add(exact.model);
                } else if ("ambiguous".equals(exact.status)) {
                    matches.addAll(exact.candidates);
                    ambiguous(diagnostics, pattern, matches);
                } else {
                    Pattern full = globToRegex(globPattern);
                    for (Model model : models) {
                        if (full.matcher(model.provider + "/" + model.id).matches()
                                || globToRegex(globPattern).matcher(model.id).matches()) {
                            matches.add(model);
                        }
                    }
                }
                if (matches.isEmpty()) noMatch(diagnostics, pattern);
                for (Model model : matches) addScoped(scoped, model, thinkingLevel);
                continue;
            }
            ResolvedReference result = resolveModelReference(
                    new Request(pattern).thinkingSuffix("lenient").fuzzy(true), models, p -> true);
            if ("not-found".equals(result.status)) {
                noMatch(diagnostics, pattern);
                continue;
            }
            if (result.warning != null) {
                diagnostics.add(new ScopeDiagnostic("warning", "invalid-thinking-level", result.warning, pattern));
            }
            List<Model> matches = "resolved".equals(result.status) ? List.of(result.model) : result.candidates;
            if ("ambiguous".equals(result.status) && matches != null) ambiguous(diagnostics, pattern, matches);
            if (matches != null) for (Model model : matches) addScoped(scoped, model, result.thinkingLevel);
        }
        return new ScopedModelResult(scoped, diagnostics);
    }

    private static void addScoped(List<ScopedModel> scoped, Model model, String thinkingLevel) {
        for (ScopedModel existing : scoped) {
            if (Thinking.modelsAreEqual(existing.model(), model)) return;
        }
        scoped.add(new ScopedModel(model, thinkingLevel == null ? null
                : welsione.pi.sdk.ai.ThinkingLevel.fromWire(thinkingLevel)));
    }

    private static void noMatch(List<ScopeDiagnostic> diagnostics, String pattern) {
        diagnostics.add(new ScopeDiagnostic("warning", "no-match", "No models match pattern \"" + pattern + "\"", pattern));
    }

    private static void ambiguous(List<ScopeDiagnostic> diagnostics, String pattern, List<Model> candidates) {
        List<String> providers = new ArrayList<>(new LinkedHashSet<>(candidates.stream().map(m -> m.provider).sorted().toList()));
        diagnostics.add(new ScopeDiagnostic("warning", "ambiguous",
                "Pattern \"" + pattern + "\" matches several providers: " + String.join(", ", providers)
                        + ". Use provider/id to choose one.", pattern));
    }

    private static Pattern globToRegex(String glob) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                case '.', '(', ')', '+', '|', '^', '$', '\\', '{', '}' -> regex.append('\\').append(c);
                default -> regex.append(c);
            }
        }
        return Pattern.compile(regex.append('$').toString(), Pattern.CASE_INSENSITIVE);
    }

    public static ScopedModelResult resolveModelScopeWithDiagnostics(List<String> patterns, ModelRuntime runtime,
                                                                     welsione.pi.sdk.util.CancellationToken signal) {
        return resolveModelScopeFromModels(patterns, runtime.getAvailable());
    }

    public static final class CliModelOptions {
        public String cliProvider;
        public String cliModel;
        public String cliThinking;
        public String inlineApiKey;
        public ModelRuntime modelRuntime;
    }

    public static final class CliModelResult {
        public Model model;
        public String thinkingLevel;
        public String warning;
        public String error;
    }

    /** Resolve a single model from CLI flags ({@code --provider}, {@code --model}, {@code --thinking}). */
    public static CliModelResult resolveCliModel(CliModelOptions options) {
        CliModelResult result = new CliModelResult();
        if (options.cliModel == null) return result;
        List<Model> models = new ArrayList<>(options.modelRuntime.getModels());
        if (models.isEmpty()) {
            result.error = "No models available. Check your installation or add models to models.json.";
            return result;
        }
        String provider = null;
        if (options.cliProvider != null) {
            provider = models.stream().map(m -> m.provider)
                    .filter(p -> p != null && p.equalsIgnoreCase(options.cliProvider)).findFirst().orElse(null);
            if (provider == null) {
                result.error = "Unknown provider \"" + options.cliProvider + "\". Use --list-models to see available providers/models.";
                return result;
            }
        }
        Usable usable = options.inlineApiKey != null ? p -> false : options.modelRuntime::hasConfiguredAuth;
        ResolvedReference ref = resolveModelReference(new Request(options.cliModel)
                .provider(provider).thinkingSuffix("strict").fuzzy(true), models, usable);
        if ("resolved".equals(ref.status)) {
            result.model = ref.model;
            result.thinkingLevel = ref.thinkingLevel;
            result.warning = ref.warning;
            return result;
        }
        if ("ambiguous".equals(ref.status)) {
            List<String> matches = ref.candidates.stream().map(m -> m.provider + "/" + m.id).sorted().toList();
            String authHint = options.inlineApiKey != null
                    ? "--api-key does not choose a provider."
                    : ref.usableCount == 0 ? "No matching provider is authenticated."
                    : "More than one matching provider is authenticated.";
            result.error = "Model \"" + options.cliModel + "\" is ambiguous across providers: "
                    + String.join(", ", matches) + ". " + authHint + " Use --provider or provider/model.";
            return result;
        }
        Target target = ref.target;
        if (target == null) {
            result.error = "Model \"" + options.cliModel + "\" not found. Use --list-models to see available models.";
            return result;
        }
        String modelId = options.cliThinking != null ? target.modelText : target.modelId;
        String fallbackThinking = options.cliThinking != null ? null : target.thinkingLevel;
        Model fallback = buildFallbackModel(target.providerModels, modelId);
        String requestedThinking = options.cliThinking != null ? options.cliThinking : fallbackThinking;
        if (requestedThinking != null && !"off".equals(requestedThinking)) fallback.reasoning = true;
        result.model = fallback;
        result.thinkingLevel = fallbackThinking;
        result.warning = "Model \"" + modelId + "\" not found for provider \"" + target.provider
                + "\". Using custom model id.";
        return result;
    }

    private static Model buildFallbackModel(List<Model> providerModels, String modelId) {
        Model base;
        String defaultId = providerModels.isEmpty() ? null : DEFAULT_MODEL_PER_PROVIDER.get(providerModels.get(0).provider);
        Model found = defaultId == null ? null : providerModels.stream().filter(m -> defaultId.equals(m.id)).findFirst().orElse(null);
        base = found != null ? found : providerModels.get(0);
        Model copy = base.copy();
        copy.id = modelId;
        copy.name = modelId;
        return copy;
    }

    public static final class InitialModelOptions {
        public List<ScopedModel> scopedModels = List.of();
        public boolean isContinuing;
        public String defaultProvider;
        public String defaultModelId;
        public String defaultThinkingLevel;
        public ModelRuntime modelRuntime;
    }

    public static final class InitialModelResult {
        public Model model;
        public welsione.pi.sdk.ai.ThinkingLevel thinkingLevel = welsione.pi.sdk.ai.ThinkingLevel.MEDIUM;
    }

    /** Find the initial model by priority: scoped models, saved default, first available model. */
    public static InitialModelResult findInitialModel(InitialModelOptions options) {
        InitialModelResult result = new InitialModelResult();
        if (options.scopedModels != null && !options.scopedModels.isEmpty() && !options.isContinuing) {
            ScopedModel first = options.scopedModels.get(0);
            result.model = first.model();
            if (first.thinkingLevel() != null) result.thinkingLevel = first.thinkingLevel();
            return result;
        }
        List<Model> models = options.modelRuntime.getModels();
        if (options.defaultProvider != null && options.defaultModelId != null) {
            Model model = models.stream().filter(m -> options.defaultProvider.equalsIgnoreCase(m.provider)
                    && options.defaultModelId.equalsIgnoreCase(m.id)).findFirst().orElse(null);
            if (model != null) {
                result.model = model;
                if (options.defaultThinkingLevel != null && Args.isValidThinkingLevel(options.defaultThinkingLevel)) {
                    result.thinkingLevel = welsione.pi.sdk.ai.ThinkingLevel.fromWire(options.defaultThinkingLevel);
                }
                return result;
            }
        }
        List<Model> available = options.modelRuntime.getAvailable();
        result.model = available.isEmpty() ? models.stream().findFirst().orElse(null) : available.get(0);
        if (result.model != null) {
            ModelResolverScope.applyDefault(result.model);
        }
        return result;
    }

    private static final class ModelResolverScope {
        static void applyDefault(Model model) {
            // No-op hook preserved for symmetry; thinking level default handled above.
        }
    }
}
