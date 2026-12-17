package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.ai.TokenEstimator;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Context compaction, ported from pi's {@code core/compaction/compaction.js}.
 *
 * <p>Estimates context tokens from the last assistant usage plus trailing messages,
 * finds a cut point that keeps roughly {@code keepRecentTokens}, and asks the active model
 * to summarize the older history into a structured checkpoint. The session manager stores
 * the checkpoint as a compaction entry (with the prompt/tool state at that boundary).</p>
 */
public final class Compaction {

    /** Compaction thresholds (pi's {@code CompactionSettings}). */
    public record Settings(boolean enabled, long reserveTokens, long keepRecentTokens) {
    }

    /** Default thresholds from pi's settings defaults. */
    public static final Settings DEFAULT_SETTINGS = new Settings(true, 16384, 20000);

    /** The result of a compaction run. */
    public record Result(String summary, String firstKeptEntryId, long tokensBefore, Usage usage) {
    }

    /** Prepared compaction work: what to summarize and where to cut. */
    public record Preparation(List<Message> messagesToSummarize, List<Message> turnPrefixMessages,
                              boolean isSplitTurn, String firstKeptEntryId, long tokensBefore,
                              String previousSummary) {
    }

    private static final String SUMMARIZATION_SYSTEM_PROMPT =
            "You are a helpful assistant that creates concise, structured summaries of conversations.";

    private static final String SUMMARIZATION_PROMPT = """
            The messages above are a conversation to summarize. Create a structured context checkpoint summary that another LLM will use to continue the work.

            Use this EXACT format:

            ## Goal
            [What is the user trying to accomplish? Can be multiple items if the session covers different tasks.]

            ## Constraints & Preferences
            - [Any constraints, preferences, or requirements mentioned by user]
            - [Or "(none)" if none were mentioned]

            ## Progress
            ### Done
            - [x] [Completed tasks/changes]

            ### In Progress
            - [ ] [Current work]

            ### Blocked
            - [Issues preventing progress, if any]

            ## Key Decisions
            - **[Decision]**: [Brief rationale]

            ## Next Steps
            1. [Ordered list of what should happen next]

            ## Critical Context
            - [Any data, examples, or references needed to continue]
            - [Or "(none)" if not applicable]

            Keep each section concise. Preserve exact file paths, function names, and error messages.""";

    private static final String UPDATE_SUMMARIZATION_PROMPT = """
            The messages above are NEW conversation messages to incorporate into the existing summary provided in <previous-summary> tags.

            Update the existing structured summary with new information. RULES:
            - PRESERVE all existing information from the previous summary
            - ADD new progress, decisions, and context from the new messages
            - UPDATE the Progress section: move items from "In Progress" to "Done" when completed
            - UPDATE "Next Steps" based on what was accomplished
            - PRESERVE exact file paths, function names, and error messages
            - If something is no longer relevant, you may remove it

            Use this EXACT format:

            ## Goal
            [Preserve existing goals, add new ones if the task expanded]

            ## Constraints & Preferences
            - [Preserve existing, add new ones discovered]

            ## Progress
            ### Done
            - [x] [Include previously done items AND newly completed items]

            ### In Progress
            - [ ] [Current work - update based on progress]

            ### Blocked
            - [Current blockers - remove if resolved]

            ## Key Decisions
            - **[Decision]**: [Brief rationale] (preserve all previous, add new)

            ## Next Steps
            1. [Update based on current state]

            ## Critical Context
            - [Preserve important context, add new if needed]

            Keep each section concise. Preserve exact file paths, function names, and error messages.""";

    private static final String TURN_PREFIX_SUMMARIZATION_PROMPT = """
            The messages above are earlier context from an ongoing conversation. Later messages are stored separately and do not need to be reconstructed.

            Create a concise checkpoint of the user's request and the progress shown above. This checkpoint will be placed before the later messages so the conversation can continue with the necessary context.

            ## Original Request
            [What did the user ask for?]

            ## Progress So Far
            - [Key decisions and work completed in these messages]

            ## Context Needed to Continue
            - [Information from these messages needed to understand the later work]

            Only summarize information explicitly present above. Do not infer or recreate later messages.""";

    private Compaction() {
    }

    // ---- token estimation ----

    /** Total context tokens from a usage record (pi's {@code calculateContextTokens}). */
    public static long calculateContextTokens(Usage usage) {
        if (usage == null) {
            return 0;
        }
        return usage.totalTokens > 0 ? usage.totalTokens
                : usage.input + usage.output + usage.cacheRead + usage.cacheWrite;
    }

    private static Usage validUsage(Message message) {
        if (message instanceof Message.AssistantMessage assistant
                && assistant.stopReason != StopReason.ABORTED
                && assistant.stopReason != StopReason.ERROR
                && assistant.usage != null
                && calculateContextTokens(assistant.usage) > 0) {
            return assistant.usage;
        }
        return null;
    }

    /** Estimate context tokens using the last valid assistant usage plus trailing message estimates. */
    public static long estimateContextTokens(List<Message> messages) {
        Usage lastUsage = null;
        int lastUsageIndex = -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Usage usage = validUsage(messages.get(i));
            if (usage != null) {
                lastUsage = usage;
                lastUsageIndex = i;
                break;
            }
        }
        if (lastUsage == null) {
            long total = 0;
            for (Message message : messages) {
                total += estimateTokens(message);
            }
            return total;
        }
        long tokens = calculateContextTokens(lastUsage);
        for (int i = lastUsageIndex + 1; i < messages.size(); i++) {
            tokens += estimateTokens(messages.get(i));
        }
        return tokens;
    }

    /** Whether compaction should trigger (pi's {@code shouldCompact}). */
    public static boolean shouldCompact(long contextTokens, int contextWindow, Settings settings) {
        if (settings == null || !settings.enabled()) {
            return false;
        }
        if (contextWindow <= 0) {
            return false;
        }
        return contextTokens > contextWindow - settings.reserveTokens();
    }

    /** Conservative chars/4 token estimate for a message (pi's {@code estimateTokens}). */
    public static long estimateTokens(Message message) {
        long chars = 0;
        if (message instanceof Message.SystemMessage system) {
            chars += contentChars(system.content);
            if (system.sections != null) {
                for (String section : system.sections.values()) {
                    if (section != null) {
                        chars += section.length();
                    }
                }
            }
            if (system.toolsAdded != null) {
                chars += Json.stringify(system.toolsAdded).length();
            }
        } else if (message instanceof Message.UserMessage user) {
            chars += contentChars(user.content);
        } else if (message instanceof Message.AssistantMessage assistant) {
            for (Content block : assistant.content) {
                if (block instanceof Content.TextContent text) {
                    chars += text.text == null ? 0 : text.text.length();
                } else if (block instanceof Content.ThinkingContent thinking) {
                    chars += thinking.thinking == null ? 0 : thinking.thinking.length();
                } else if (block instanceof Content.ToolCall call) {
                    chars += call.name == null ? 0 : call.name.length();
                    chars += call.arguments == null ? 2 : Json.stringify(call.arguments).length();
                }
            }
        } else if (message instanceof Message.ToolResultMessage result) {
            chars += contentChars(result.content);
        }
        return (long) Math.ceil(chars / 4.0);
    }

    private static long contentChars(Object content) {
        if (content instanceof String text) {
            return text.length();
        }
        if (content instanceof List<?> parts) {
            long chars = 0;
            for (Object part : parts) {
                if (part instanceof Content.TextContent text && text.text != null) {
                    chars += text.text.length();
                } else if (part instanceof Content.ImageContent) {
                    chars += TokenEstimator.ESTIMATED_IMAGE_CHARS;
                } else if (part instanceof Content.ThinkingContent thinking && thinking.thinking != null) {
                    chars += thinking.thinking.length();
                } else if (part instanceof Content.ToolCall call) {
                    chars += call.name == null ? 0 : call.name.length();
                    chars += call.arguments == null ? 2 : Json.stringify(call.arguments).length();
                }
            }
            return chars;
        }
        return 0;
    }

    // ---- preparation ----

    /**
     * Prepare compaction for the current session projection: find where to cut, which
     * messages to summarize, and any previous summary to update.
     *
     * @return {@code null} when there is nothing to compact
     */
    public static Preparation prepareCompaction(SessionManager sessionManager, Settings settings) {
        SessionManager.Projection projection = sessionManager.buildSessionProjection();
        List<SessionManager.ProjectedEntry> entries = projection.entries();
        if (entries.isEmpty()) {
            return null;
        }
        int boundaryStart = 0;
        String previousSummary = null;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).sourceEntry() instanceof SessionEntry.CompactionEntry compaction) {
                previousSummary = compaction.summary;
                boundaryStart = i + 1;
            }
        }
        long tokensBefore = estimateContextTokens(projection.messages());
        List<Integer> cutPoints = new ArrayList<>();
        for (int i = boundaryStart; i < entries.size(); i++) {
            SessionEntry source = entries.get(i).sourceEntry();
            if (source instanceof SessionEntry.CompactionEntry) {
                continue;
            }
            boolean cuttable = entries.get(i).messages().stream()
                    .anyMatch(m -> m instanceof Message.UserMessage || m instanceof Message.AssistantMessage);
            if (cuttable) {
                cutPoints.add(i);
            }
        }
        if (cutPoints.isEmpty()) {
            return null;
        }
        long keepRecentTokens = settings == null ? DEFAULT_SETTINGS.keepRecentTokens() : settings.keepRecentTokens();
        int cutIndex = cutPoints.get(0);
        long accumulated = 0;
        for (int i = entries.size() - 1; i >= boundaryStart; i--) {
            long entryTokens = 0;
            for (Message message : entries.get(i).messages()) {
                entryTokens += estimateTokens(message);
            }
            if (entryTokens == 0) {
                continue;
            }
            accumulated += entryTokens;
            if (accumulated >= keepRecentTokens) {
                int chosen = -1;
                for (int candidate : cutPoints) {
                    if (candidate >= i) {
                        chosen = candidate;
                        break;
                    }
                }
                cutIndex = chosen >= 0 ? chosen : cutPoints.get(cutPoints.size() - 1);
                break;
            }
        }
        boolean startsTurn = isTurnStart(entries.get(cutIndex).messages());
        int turnStartIndex = -1;
        if (!startsTurn) {
            for (int i = cutIndex - 1; i >= boundaryStart; i--) {
                if (isTurnStart(entries.get(i).messages())) {
                    turnStartIndex = i;
                    break;
                }
            }
        }
        boolean isSplitTurn = !startsTurn && turnStartIndex >= 0;
        int historyEnd = isSplitTurn ? turnStartIndex : cutIndex;
        List<Message> messagesToSummarize = flattenMessages(entries, boundaryStart, historyEnd);
        List<Message> turnPrefixMessages = isSplitTurn
                ? flattenMessages(entries, turnStartIndex, cutIndex) : List.of();
        if (messagesToSummarize.isEmpty() && turnPrefixMessages.isEmpty()) {
            return null;
        }
        String firstKeptEntryId = entries.get(cutIndex).sourceEntry().id();
        return new Preparation(messagesToSummarize, turnPrefixMessages, isSplitTurn,
                firstKeptEntryId, tokensBefore, previousSummary);
    }

    private static boolean isTurnStart(List<Message> messages) {
        return messages.stream().anyMatch(m -> m instanceof Message.UserMessage);
    }

    private static List<Message> flattenMessages(List<SessionManager.ProjectedEntry> entries, int from, int to) {
        List<Message> result = new ArrayList<>();
        for (int i = from; i < to; i++) {
            for (Message message : entries.get(i).messages()) {
                if (!(message instanceof Message.SystemMessage)) {
                    result.add(message);
                }
            }
        }
        return result;
    }

    // ---- summarization ----

    /** Run compaction: generate summary (plus optional turn-prefix summary) via the model. */
    public static Result compact(Preparation preparation, Model model, StreamFn streamFn,
                                 ThinkingLevel thinkingLevel, Long timeoutMs, String customInstructions) {
        String summary;
        Usage usage;
        if (preparation.isSplitTurn() && !preparation.turnPrefixMessages().isEmpty()) {
            String historyText = preparation.previousSummary() == null ? "No prior history." : preparation.previousSummary();
            Usage historyUsage = null;
            if (!preparation.messagesToSummarize().isEmpty()) {
                SummaryResponse history = generateSummaryInternal(preparation.messagesToSummarize(), model, streamFn,
                        thinkingLevel, timeoutMs, customInstructions, preparation.previousSummary());
                historyText = history.text();
                historyUsage = history.usage();
            }
            SummaryResponse prefix = generateTurnPrefixSummary(preparation.turnPrefixMessages(), model, streamFn,
                    thinkingLevel, timeoutMs, customInstructions);
            summary = historyText + "\n\n---\n\n**Turn Context (split turn):**\n\n" + prefix.text();
            usage = combineUsage(historyUsage, prefix.usage());
        } else {
            SummaryResponse response = generateSummaryInternal(preparation.messagesToSummarize(), model, streamFn,
                    thinkingLevel, timeoutMs, customInstructions, preparation.previousSummary());
            summary = response.text();
            usage = response.usage();
        }
        return new Result(summary, preparation.firstKeptEntryId(), preparation.tokensBefore(), usage);
    }

    private record SummaryResponse(String text, Usage usage) {
    }

    private static SummaryResponse generateSummaryInternal(List<Message> messages, Model model, StreamFn streamFn,
                                                   ThinkingLevel thinkingLevel, Long timeoutMs,
                                                   String customInstructions, String previousSummary) {
        String basePrompt = previousSummary != null && !previousSummary.isEmpty()
                ? UPDATE_SUMMARIZATION_PROMPT : SUMMARIZATION_PROMPT;
        if (customInstructions != null && !customInstructions.isBlank()) {
            basePrompt = basePrompt + "\n\nAdditional focus: " + customInstructions;
        }
        StringBuilder promptText = new StringBuilder("<conversation>\n")
                .append(serializeConversation(messages))
                .append("\n</conversation>\n\n");
        if (previousSummary != null && !previousSummary.isEmpty()) {
            promptText.append("<previous-summary>\n").append(previousSummary).append("\n</previous-summary>\n\n");
        }
        promptText.append(basePrompt);
        return callSummary(promptText.toString(), "Summarization", model, streamFn, thinkingLevel, timeoutMs);
    }

    private static SummaryResponse generateTurnPrefixSummary(List<Message> messages, Model model, StreamFn streamFn,
                                                             ThinkingLevel thinkingLevel, Long timeoutMs,
                                                             String customInstructions) {
        StringBuilder promptText = new StringBuilder("# Conversation\n")
                .append(serializeConversation(messages))
                .append("\n\n# Instructions\n")
                .append(TURN_PREFIX_SUMMARIZATION_PROMPT);
        if (customInstructions != null && !customInstructions.isBlank()) {
            promptText.append("\n\nAdditional focus: ").append(customInstructions);
        }
        return callSummary(promptText.toString(), "Turn prefix summarization", model, streamFn, thinkingLevel, timeoutMs);
    }

    private static SummaryResponse callSummary(String promptText, String label, Model model, StreamFn streamFn,
                                               ThinkingLevel thinkingLevel, Long timeoutMs) {
        Message.SystemMessage system = new Message.SystemMessage(SUMMARIZATION_SYSTEM_PROMPT, System.currentTimeMillis());
        Message.UserMessage user = new Message.UserMessage(
                List.of(new Content.TextContent(promptText)), System.currentTimeMillis());
        StreamOptions options = StreamOptions.defaults();
        options.timeoutMs = timeoutMs;
        if (model.reasoning && thinkingLevel != null && thinkingLevel != ThinkingLevel.OFF) {
            options.reasoning = thinkingLevel;
        }
        AssistantMessageEventStream stream = streamFn.stream(model, List.of(system, user), options);
        Message.AssistantMessage response = stream.awaitResult();
        if (response.stopReason == StopReason.ERROR) {
            throw new IllegalStateException(label + " failed: "
                    + (response.errorMessage == null ? "Unknown error" : response.errorMessage));
        }
        if (response.stopReason == StopReason.LENGTH) {
            throw new IllegalStateException(label + " failed: generation hit the token cap and the summary is incomplete");
        }
        if (response.content.stream().anyMatch(block -> block instanceof Content.ToolCall)) {
            throw new IllegalStateException(label + " attempted to call a tool");
        }
        return new SummaryResponse(Content.contentText(response.content), response.usage);
    }

    public static String serializeConversation(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        for (Message message : messages) {
            if (message instanceof Message.SystemMessage) {
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                sb.append("[User]: ").append(Content.contentText(user.content)).append("\n\n");
            } else if (message instanceof Message.AssistantMessage assistant) {
                StringBuilder line = new StringBuilder();
                String text = Content.contentText(assistant.content);
                if (!text.isEmpty()) {
                    line.append(text);
                }
                for (Content block : assistant.content) {
                    if (block instanceof Content.ToolCall call) {
                        if (line.length() > 0) {
                            line.append("\n");
                        }
                        line.append("[Tool call: ").append(call.name).append("(")
                                .append(call.arguments == null ? "{}" : Json.stringify(call.arguments)).append(")]");
                    }
                }
                if (line.length() > 0) {
                    sb.append("[Assistant]: ").append(line).append("\n\n");
                }
            } else if (message instanceof Message.ToolResultMessage result) {
                sb.append("[Tool result (").append(result.toolName).append(")]: ")
                        .append(Content.contentText(result.content)).append("\n\n");
            }
        }
        return sb.toString().stripTrailing();
    }

    /** Public generation result with summary text and provider usage. */
    public record GenerationResult(String text, Usage usage) {
    }

    /** Generate a conversation summary with usage (public wrapper for {@link #generateSummary}). */
    public static GenerationResult generateSummaryWithUsage(List<Message> messages, Model model, StreamFn streamFn,
                                                              ThinkingLevel thinkingLevel, Long timeoutMs,
                                                              String customInstructions, String previousSummary) {
        SummaryResponse response = generateSummaryInternal(messages, model, streamFn, thinkingLevel, timeoutMs,
                customInstructions, previousSummary);
        return new GenerationResult(response.text(), response.usage());
    }

    /** Generate a conversation summary text (pi's {@code generateSummary}). */
    public static String generateSummary(List<Message> messages, Model model, StreamFn streamFn,
                                         ThinkingLevel thinkingLevel, Long timeoutMs,
                                         String customInstructions, String previousSummary) {
        return generateSummaryWithUsage(messages, model, streamFn, thinkingLevel, timeoutMs,
                customInstructions, previousSummary).text();
    }

    /** Usage from the latest valid assistant message in entries, or {@code null}. */
    public static Usage getLastAssistantUsage(List<SessionEntry> entries) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            SessionEntry entry = entries.get(i);
            if (entry instanceof SessionEntry.MessageEntry messageEntry) {
                Usage usage = validUsage(messageEntry.message);
                if (usage != null) {
                    return usage;
                }
            }
        }
        return null;
    }

    /** Find the closest turn-start entry at or before {@code entryIndex}, or -1. */
    public static int findTurnStartIndex(List<SessionEntry> entries, int entryIndex, int startIndex) {
        for (int i = entryIndex; i >= startIndex; i--) {
            SessionEntry entry = entries.get(i);
            if (entry instanceof SessionEntry.MessageEntry messageEntry
                    && messageEntry.message instanceof Message.UserMessage) {
                return i;
            }
            if (entry instanceof SessionEntry.CompactionEntry
                    || entry instanceof SessionEntry.BranchSummaryEntry
                    || entry instanceof SessionEntry.CustomMessageEntry) {
                return i;
            }
        }
        return -1;
    }

    // ---- cut points and branch preparation (pi root exports) ----

    public record CutPointResult(int firstKeptEntryIndex, int turnStartIndex, boolean isSplitTurn) {
    }

    private static boolean isCutPointMessage(Message message) {
        return !(message instanceof Message.SystemMessage) && !(message instanceof Message.ToolResultMessage);
    }

    private static boolean isTurnStartMessage(Message message) {
        return message instanceof Message.UserMessage;
    }

    private static boolean isTurnStartEntry(SessionEntry entry) {
        if (entry instanceof SessionEntry.CompactionEntry) return false;
        for (Message message : SessionManager.sessionEntryToContextMessages(entry)) {
            if (isTurnStartMessage(message)) return true;
        }
        return false;
    }

    private static List<Integer> findValidCutPoints(List<SessionEntry> entries, int startIndex, int endIndex) {
        List<Integer> cuts = new ArrayList<>();
        for (int i = startIndex; i < endIndex && i < entries.size(); i++) {
            SessionEntry entry = entries.get(i);
            if (entry instanceof SessionEntry.CompactionEntry) continue;
            boolean valid = false;
            for (Message message : SessionManager.sessionEntryToContextMessages(entry)) {
                if (isCutPointMessage(message)) {
                    valid = true;
                    break;
                }
            }
            if (valid) cuts.add(i);
        }
        return cuts;
    }

    /** Find the cut point keeping roughly {@code keepRecentTokens} recent context. */
    public static CutPointResult findCutPoint(List<SessionEntry> entries, int startIndex, int endIndex,
                                              long keepRecentTokens) {
        List<Integer> cutPoints = findValidCutPoints(entries, startIndex, endIndex);
        if (cutPoints.isEmpty()) {
            return new CutPointResult(startIndex, -1, false);
        }
        long accumulated = 0;
        int cutIndex = cutPoints.get(0);
        for (int i = Math.min(endIndex, entries.size()) - 1; i >= startIndex; i--) {
            long messageTokens = 0;
            for (Message message : SessionManager.sessionEntryToContextMessages(entries.get(i))) {
                messageTokens += estimateTokens(message);
            }
            if (messageTokens == 0) continue;
            accumulated += messageTokens;
            if (accumulated >= keepRecentTokens) {
                int chosen = -1;
                for (int candidate : cutPoints) {
                    if (candidate >= i) {
                        chosen = candidate;
                        break;
                    }
                }
                cutIndex = chosen >= 0 ? chosen : cutPoints.get(cutPoints.size() - 1);
                break;
            }
        }
        while (cutIndex > startIndex) {
            SessionEntry prev = entries.get(cutIndex - 1);
            if (prev instanceof SessionEntry.CompactionEntry
                    || !SessionManager.sessionEntryToContextMessages(prev).isEmpty()) {
                break;
            }
            cutIndex--;
        }
        SessionEntry cutEntry = entries.get(cutIndex);
        boolean startsTurn = isTurnStartEntry(cutEntry);
        int turnStartIndex = startsTurn ? -1 : findTurnStartIndex(entries, cutIndex, startIndex);
        return new CutPointResult(cutIndex, turnStartIndex, !startsTurn && turnStartIndex != -1);
    }

    public record BranchPreparation(List<Message> messages, FileOperations fileOps, long totalTokens) {
    }

    private static Message messageFromBranchEntry(SessionEntry entry, SessionEntry.ContextEditEntry edit) {
        if (entry instanceof SessionEntry.MessageEntry messageEntry) {
            if (messageEntry.message instanceof Message.ToolResultMessage) return null;
            if (edit != null) {
                List<Message> projected = SessionManager.projectContextEntry(entry, edit);
                return projected.isEmpty() ? null : projected.get(0);
            }
            return messageEntry.message;
        }
        if (entry instanceof SessionEntry.CustomMessageEntry) {
            if (edit != null) {
                List<Message> projected = SessionManager.projectContextEntry(entry, edit);
                return projected.isEmpty() ? null : projected.get(0);
            }
            List<Message> converted = SessionManager.sessionEntryToContextMessages(entry);
            return converted.isEmpty() ? null : converted.get(0);
        }
        if (entry instanceof SessionEntry.BranchSummaryEntry || entry instanceof SessionEntry.CompactionEntry) {
            List<Message> converted = SessionManager.sessionEntryToContextMessages(entry);
            return converted.isEmpty() ? null : converted.get(0);
        }
        return null;
    }

    private static void extractFileOpsFromMessage(Message message, FileOperations fileOps) {
        if (message instanceof Message.ToolResultMessage toolResult) {
            // Nested calls are not represented on Java tool results yet.
            return;
        }
        if (!(message instanceof Message.AssistantMessage assistant) || assistant.content == null) return;
        for (Content content : assistant.content) {
            if (content instanceof Content.ToolCall call) {
                JsonNode pathNode = call.arguments == null ? null : call.arguments.get("path");
                if (pathNode == null || !pathNode.isTextual()) continue;
                String path = pathNode.asText();
                if ("read".equals(call.name)) fileOps.read.add(path);
                else if ("write".equals(call.name)) fileOps.written.add(path);
                else if ("edit".equals(call.name)) fileOps.edited.add(path);
            }
        }
    }

    /** Prepare branch entries for summarization under an optional token budget. */
    public static BranchPreparation prepareBranchEntries(List<SessionEntry> entries, long tokenBudget) {
        FileOperations fileOps = new FileOperations();
        if (entries != null) {
            for (SessionEntry entry : entries) {
                if (entry instanceof SessionEntry.BranchSummaryEntry branch
                        && !Boolean.TRUE.equals(branch.fromHook) && branch.details != null) {
                    JsonNode details = branch.details;
                    if (details.path("readFiles").isArray()) {
                        for (JsonNode f : details.get("readFiles")) if (f.isTextual()) fileOps.read.add(f.asText());
                    }
                    if (details.path("modifiedFiles").isArray()) {
                        for (JsonNode f : details.get("modifiedFiles")) if (f.isTextual()) fileOps.edited.add(f.asText());
                    }
                }
            }
        }
        java.util.Map<String, SessionEntry.ContextEditEntry> edits = new LinkedHashMap<>();
        if (entries != null) {
            for (SessionEntry entry : entries) {
                if (entry instanceof SessionEntry.ContextEditEntry edit) edits.put(edit.targetId, edit);
            }
        }
        List<Message> messages = new ArrayList<>();
        long totalTokens = 0;
        if (entries != null) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                SessionEntry entry = entries.get(i);
                SessionEntry.ContextEditEntry edit = edits.get(entry.id());
                Message message = messageFromBranchEntry(entry, edit);
                if (message == null) continue;
                extractFileOpsFromMessage(message, fileOps);
                long tokens = estimateTokens(message);
                if (tokenBudget > 0 && totalTokens + tokens > tokenBudget) {
                    if (entry instanceof SessionEntry.CompactionEntry || entry instanceof SessionEntry.BranchSummaryEntry) {
                        if (totalTokens < tokenBudget * 0.9) {
                            messages.add(0, message);
                            totalTokens += tokens;
                        }
                    }
                    break;
                }
                messages.add(0, message);
                totalTokens += tokens;
            }
        }
        return new BranchPreparation(messages, fileOps, totalTokens);
    }

    /** Entries between two leaves for branch summarization, plus their common ancestor. */
    public record BranchCollection(List<SessionEntry> entries, String commonAncestorId) {
    }

    /** Collect entries from {@code oldLeafId} to the common ancestor with {@code newLeafId}. */
    public static BranchCollection collectEntriesForBranchSummary(SessionManager session, String oldLeafId,
                                                                   String newLeafId) {
        if (oldLeafId == null) {
            return new BranchCollection(List.of(), null);
        }
        java.util.Set<String> oldPath = new java.util.HashSet<>();
        for (SessionEntry entry : session.getBranch(oldLeafId)) {
            oldPath.add(entry.id());
        }
        List<SessionEntry> newPath = newLeafId == null ? List.of() : session.getBranch(newLeafId);
        String commonAncestorId = null;
        for (int i = newPath.size() - 1; i >= 0; i--) {
            if (oldPath.contains(newPath.get(i).id())) {
                commonAncestorId = newPath.get(i).id();
                break;
            }
        }
        List<SessionEntry> entries = new ArrayList<>();
        String current = oldLeafId;
        while (current != null && !current.equals(commonAncestorId)) {
            SessionEntry entry = session.getEntry(current);
            if (entry == null) {
                break;
            }
            entries.add(entry);
            current = entry.parentId();
        }
        java.util.Collections.reverse(entries);
        return new BranchCollection(entries, commonAncestorId);
    }

    // ---- branch summarization (pi's core/compaction/branch-summarization.js) ----

    private static final String BRANCH_SUMMARY_PREAMBLE = "The user explored a different conversation branch before returning here.\nSummary of that exploration:\n\n";

    private static final String BRANCH_SUMMARY_PROMPT = """
            Create a structured summary of this conversation branch for context when returning later.

            Use this EXACT format:

            ## Goal
            [What was the user trying to accomplish in this branch?]

            ## Constraints & Preferences
            - [Any constraints, preferences, or requirements mentioned]
            - [Or "(none)" if none were mentioned]

            ## Progress
            ### Done
            - [x] [Completed tasks/changes]

            ### In Progress
            - [ ] [Work that was started but not finished]

            ### Blocked
            - [Issues preventing progress, if any]

            ## Key Decisions
            - **[Decision]**: [Brief rationale]

            ## Next Steps
            1. [What should happen next to continue this work]

            Keep each section concise. Preserve exact file paths, function names, and error messages.""";

    public record BranchSummaryResult(String summary, Usage usage) {
    }

    /** Generate a summary of abandoned branch messages (pi's {@code generateBranchSummary}). */
    public static BranchSummaryResult generateBranchSummary(List<Message> messages, Model model, StreamFn streamFn,
                                                             ThinkingLevel thinkingLevel, Long timeoutMs,
                                                             String customInstructions, boolean replaceInstructions) {
        if (messages == null || messages.isEmpty()) {
            return new BranchSummaryResult("No content to summarize", null);
        }
        String conversation = serializeConversation(Transcript.convertToLlm(messages));
        String instructions;
        if (replaceInstructions && customInstructions != null && !customInstructions.isBlank()) {
            instructions = customInstructions;
        } else if (customInstructions != null && !customInstructions.isBlank()) {
            instructions = BRANCH_SUMMARY_PROMPT + "\n\nAdditional focus: " + customInstructions;
        } else {
            instructions = BRANCH_SUMMARY_PROMPT;
        }
        String promptText = "<conversation>\n" + conversation + "\n</conversation>\n\n" + instructions;
        SummaryResponse response = callSummary(promptText, "Branch summarization", model, streamFn, thinkingLevel, timeoutMs);
        String summary = BRANCH_SUMMARY_PREAMBLE + (response.text() == null ? "" : response.text());
        return new BranchSummaryResult(summary, response.usage());
    }

    /** Generate a bug-report summary for the current session (pi's bug-report.ts). */
    public static String summarizeForBugReport(List<Message> messages, String hint, Model model,
                                               StreamFn streamFn, ThinkingLevel thinkingLevel, Long timeoutMs) {
        String conversation = serializeConversation(Transcript.convertToLlm(messages));
        if (conversation.length() > 60_000) {
            conversation = conversation.substring(0, 20_000) + "\n\n[... middle omitted ...]\n\n"
                    + conversation.substring(conversation.length() - 40_000);
        }
        StringBuilder prompt = new StringBuilder();
        prompt.append("Summarize what the user was trying to do and what went wrong in this agent session ")
                .append("for a bug report. Focus on errors, unexpected behavior, and the steps that led to them. ")
                .append("Keep it concise but include exact error messages and commands.\n\n");
        if (hint != null && !hint.isBlank()) {
            prompt.append("User hint: ").append(hint).append("\n\n");
        }
        prompt.append("<conversation>\n").append(conversation).append("\n</conversation>");
        return callSummary(prompt.toString(), "Bug report summarization", model, streamFn, thinkingLevel, timeoutMs).text();
    }

    private static Usage combineUsage(Usage first, Usage second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        Usage combined = new Usage(
                first.input + second.input,
                first.output + second.output,
                first.cacheRead + second.cacheRead,
                first.cacheWrite + second.cacheWrite);
        combined.totalTokens = first.totalTokens + second.totalTokens;
        combined.reasoning = first.reasoning != null || second.reasoning != null
                ? (first.reasoning == null ? 0 : first.reasoning) + (second.reasoning == null ? 0 : second.reasoning)
                : null;
        return combined;
    }
}
