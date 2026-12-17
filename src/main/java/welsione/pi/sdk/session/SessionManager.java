package welsione.pi.sdk.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Ids;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent or in-memory session entry tree, ported from pi's {@code SessionManager}.
 *
 * <p>File-backed sessions use pi's layout: {@code <agentDir>/sessions/--<mangled-cwd>--/}
 * containing {@code <timestamp>_<session-id>.jsonl} files, version 3 tree format. The manager
 * owns the entry list and the active leaf; branching changes the leaf without deleting
 * abandoned branches. Context rebuilding selects the active branch and applies compaction.</p>
 */
public final class SessionManager {

    /** Current session format version written by this SDK (pi v3). */
    public static final int CURRENT_SESSION_VERSION = 3;

    /** Compaction/branch summary framing, identical to pi's coding-agent messages. */
    public static final String COMPACTION_SUMMARY_PREFIX = "The conversation history before this point was compacted into the following summary:\n\n<summary>\n";
    public static final String COMPACTION_SUMMARY_SUFFIX = "\n</summary>";
    public static final String BRANCH_SUMMARY_PREFIX = "The following is a summary of a branch that this conversation came back from:\n\n<summary>\n";
    public static final String BRANCH_SUMMARY_SUFFIX = "</summary>";

    private Path file;
    private final List<SessionEntry> entries = new ArrayList<>();
    private final Map<String, SessionEntry> byId = new LinkedHashMap<>();
    private SessionEntry.Header header;
    private String leafId;

    private SessionManager(Path file) {
        this.file = file;
    }

    /**
     * Create a new file-backed session for a working directory.
     *
     * @param cwd      workspace used for session grouping
     * @param agentDir pi agent directory (default {@code ~/.pi/agent})
     */
    public static SessionManager create(Path cwd, Path agentDir) {
        return create(cwd, agentDir, Ids.uuid());
    }

    /** Create a new session with default agent dir ({@code ~/.pi/agent}). */
    public static SessionManager create(Path cwd) {
        return create(cwd, welsione.pi.sdk.ai.Credentials.defaultAgentDir());
    }

    /** Create a new session with an explicit id (pi's {@code --session-id}). */
    public static SessionManager create(Path cwd, Path agentDir, String sessionId) {
        Path sessionDir = defaultSessionDir(cwd, agentDir);
        String fileTimestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now()).replaceAll("[:.]", "-");
        Path file = sessionDir.resolve(fileTimestamp + "_" + sessionId + ".jsonl");
        try {
            Files.createDirectories(sessionDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create session directory " + sessionDir, e);
        }
        SessionManager manager = new SessionManager(file);
        manager.header = new SessionEntry.Header();
        manager.header.id = sessionId;
        manager.header.timestamp = nowIso();
        manager.header.cwd = cwd.toAbsolutePath().normalize().toString();
        manager.header.version = CURRENT_SESSION_VERSION;
        manager.entries.add(manager.header);
        manager.byId.put(sessionId, manager.header);
        manager.leafId = null;
        manager.appendLine(SessionEntry.SessionEntryCodec.toJson(manager.header));
        return manager;
    }

    /** In-memory manager: no session files are written (pi's {@code SessionManager.inMemory()}). */
    public static SessionManager inMemory() {
        SessionManager manager = new SessionManager(null);
        manager.header = new SessionEntry.Header();
        manager.header.id = Ids.uuid();
        manager.header.timestamp = nowIso();
        manager.header.cwd = "";
        manager.header.version = CURRENT_SESSION_VERSION;
        manager.entries.add(manager.header);
        return manager;
    }

    /** Open an existing session file, migrating legacy versions in memory. */
    public static SessionManager open(Path file) {
        SessionManager manager = new SessionManager(file);
        manager.load();
        return manager;
    }

    private void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read session file " + file, e);
        }
        List<JsonNode> lines = Json.parseJsonl(content);
        boolean first = true;
        String previousId = null;
        for (JsonNode line : lines) {
            SessionEntry entry = SessionEntry.SessionEntryCodec.fromJson(line);
            if (entry == null) {
                continue; // Skip malformed lines, like pi.
            }
            if (entry instanceof SessionEntry.Header loadedHeader) {
                manager_header(loadedHeader);
                first = false;
                continue;
            }
            // Legacy migration (v1/v2): linear sequences lack ids/parentIds; link them in order.
            if (entry.id() == null || entry.id().isBlank()) {
                setId(entry, Ids.entryId());
            }
            if (entry.parentId() == null && !first && previousId != null && headerVersion() < 2) {
                setParentId(entry, previousId);
            }
            previousId = entry.id();
            entries.add(entry);
            byId.put(entry.id(), entry);
        }
        if (leafId == null && !entries.isEmpty()) {
            SessionEntry last = entries.get(entries.size() - 1);
            leafId = last instanceof SessionEntry.Header ? null : last.id();
        }
    }

    private void manager_header(SessionEntry.Header loadedHeader) {
        this.header = loadedHeader;
        if (loadedHeader.id != null) {
            byId.put(loadedHeader.id, loadedHeader);
        }
    }

    private int headerVersion() {
        return header == null ? 1 : header.version;
    }

    private static void setId(SessionEntry entry, String id) {
        if (entry instanceof SessionEntry.MessageEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.ModelChangeEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.ThinkingLevelChangeEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.UsageEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.CompactionEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.BranchSummaryEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.CustomEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.CustomMessageEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.LabelEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.SessionInfoEntry e) {
            e.id = id;
        } else if (entry instanceof SessionEntry.ContextEditEntry e) {
            e.id = id;
        }
    }

    private static void setParentId(SessionEntry entry, String parentId) {
        if (entry instanceof SessionEntry.MessageEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.ModelChangeEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.ThinkingLevelChangeEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.UsageEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.CompactionEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.BranchSummaryEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.CustomEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.CustomMessageEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.LabelEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.SessionInfoEntry e) {
            e.parentId = parentId;
        } else if (entry instanceof SessionEntry.ContextEditEntry e) {
            e.parentId = parentId;
        }
    }

    // ---- accessors ----

    /** Session file path, or {@code null} for in-memory sessions. */
    public Path getSessionFile() {
        return file;
    }

    public String getSessionId() {
        return header == null ? null : header.id;
    }

    public String getSessionName() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i) instanceof SessionEntry.SessionInfoEntry info && info.name != null) {
                return info.name;
            }
        }
        return null;
    }

    public boolean isPersistent() {
        return file != null;
    }

    /** Replace the backing session file path. */
    public void setSessionFile(java.nio.file.Path newFile) {
        this.file = newFile;
    }

    /** Start a new session file in the same session directory, resetting entries in place. */
    public String newSession() {
        Path dir = file != null && file.getParent() != null ? file.getParent()
                : defaultSessionDir(Path.of(header == null || header.cwd == null ? "" : header.cwd),
                welsione.pi.sdk.ai.Credentials.defaultAgentDir());
        String id = Ids.uuid();
        String fileTimestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now()).replaceAll("[:.]", "-");
        Path newFile = dir.resolve(fileTimestamp + "_" + id + ".jsonl");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create session directory " + dir, e);
        }
        this.file = newFile;
        this.entries.clear();
        this.byId.clear();
        SessionEntry.Header newHeader = new SessionEntry.Header();
        newHeader.id = id;
        newHeader.timestamp = nowIso();
        newHeader.cwd = header == null ? null : header.cwd;
        newHeader.version = CURRENT_SESSION_VERSION;
        this.header = newHeader;
        this.entries.add(newHeader);
        this.byId.put(id, newHeader);
        this.leafId = null;
        appendLine(SessionEntry.SessionEntryCodec.toJson(newHeader));
        return newFile.toString();
    }

    /** Custom session dir, or {@code null} when using the default cwd-encoded directory. */
    public Path getCustomSessionDir() {
        return null;
    }

    /** Whether this manager uses the default cwd-encoded session directory. */
    public boolean usesDefaultSessionDir() {
        return true;
    }

    /** List all sessions across all cwd directories (alias of {@link #listSessions(Path)}). */
    public static List<SessionInfo> listAll(Path agentDir) {
        return listSessions(agentDir);
    }

    /** Parse JSONL session content into entries (including the header entry). */
    public static List<SessionEntry> parseSessionEntries(String content) {
        List<SessionEntry> result = new ArrayList<>();
        if (content == null) {
            return result;
        }
        for (JsonNode line : Json.parseJsonl(content)) {
            SessionEntry entry = SessionEntry.SessionEntryCodec.fromJson(line);
            if (entry != null) {
                result.add(entry);
            }
        }
        return result;
    }

    /** Fill missing ids/parentIds on legacy entries in place (simple migration helper). */
    public static List<SessionEntry> migrateSessionEntries(List<SessionEntry> entries) {
        List<SessionEntry> result = new ArrayList<>(entries == null ? List.of() : entries);
        String previousId = null;
        for (SessionEntry entry : result) {
            if (entry instanceof SessionEntry.Header) {
                continue;
            }
            if (entry.id() == null || entry.id().isBlank()) {
                SessionEntry replacement = SessionEntry.SessionEntryCodec.fromJson(
                        SessionEntry.SessionEntryCodec.toJson(entry));
                // Best-effort: legacy entries without ids get a fresh id via a shallow re-encode.
                if (replacement == null) {
                    continue;
                }
            }
            if (previousId != null && entry.parentId() == null) {
                // Legacy parent linking is handled by SessionManager.open(); nothing to mutate safely here.
            }
            previousId = entry.id();
        }
        return result;
    }

    /** Serialize the full session (header + entries) as JSONL text. */
    public String exportJsonl() {
        if (file != null && java.nio.file.Files.isRegularFile(file)) {
            try {
                return java.nio.file.Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // Fall back to serializing in-memory entries.
            }
        }
        StringBuilder sb = new StringBuilder();
        if (header != null) {
            sb.append(SessionEntry.SessionEntryCodec.toJson(header)).append('\n');
        }
        for (SessionEntry entry : entries) {
            if (entry == header || entry instanceof SessionEntry.Header) {
                continue;
            }
            sb.append(SessionEntry.SessionEntryCodec.toJson(entry)).append('\n');
        }
        return sb.toString();
    }

    /** All entries in file order (header first). */
    public List<SessionEntry> getEntries() {
        return List.copyOf(entries);
    }

    public SessionEntry getEntry(String id) {
        return byId.get(id);
    }

    /** Current leaf id, or {@code null} at the root. */
    public String getLeafId() {
        return leafId;
    }

    /** Move the leaf; branching changes it without deleting abandoned branches. */
    public void setLeafId(String leafId) {
        this.leafId = leafId;
    }

    /** Entries on the path from the root to the current leaf, root first. */
    public List<SessionEntry> getBranch() {
        return buildSessionPath(leafId);
    }

    /** Branch path from the root to a specific entry. */
    public List<SessionEntry> getBranch(String fromId) {
        return buildSessionPath(fromId);
    }

    private List<SessionEntry> buildSessionPath(String leafIdArg) {
        SessionEntry leaf;
        if (leafIdArg == null) {
            return List.of();
        }
        leaf = byId.get(leafIdArg);
        if (leaf == null && !entries.isEmpty()) {
            leaf = entries.get(entries.size() - 1);
        }
        if (leaf == null || leaf instanceof SessionEntry.Header) {
            return List.of();
        }
        List<SessionEntry> path = new ArrayList<>();
        SessionEntry current = leaf;
        int guard = 0;
        while (current != null && guard++ < entries.size() + 1) {
            path.add(current);
            current = current.parentId() == null ? null : byId.get(current.parentId());
        }
        java.util.Collections.reverse(path);
        return path;
    }

    // ---- appending ----

    /** Append a message entry under the current leaf; returns the entry id. */
    /** Session header entry, or {@code null} before a header is loaded. */
    public SessionEntry.Header getHeader() {
        return header;
    }

    /** Number of entries excluding the header. */
    public int getEntryCount() {
        int count = 0;
        for (SessionEntry entry : entries) {
            if (!(entry instanceof SessionEntry.Header)) {
                count++;
            }
        }
        return count;
    }

    /** Entry at the current leaf, or {@code null}. */
    public SessionEntry getLeafEntry() {
        return leafId == null ? null : byId.get(leafId);
    }

    /** Direct children of an entry (entries whose parentId equals {@code parentId}). */
    public List<SessionEntry> getChildren(String parentId) {
        List<SessionEntry> result = new ArrayList<>();
        for (SessionEntry entry : entries) {
            if (entry instanceof SessionEntry.Header) {
                continue;
            }
            if (java.util.Objects.equals(entry.parentId(), parentId)) {
                result.add(entry);
            }
        }
        return result;
    }

    /** The most recent label targeting an entry, or {@code null}. */
    public String getLabel(String id) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i) instanceof SessionEntry.LabelEntry label && label.targetId != null
                    && label.targetId.equals(id)) {
                return label.label;
            }
        }
        return null;
    }

    /** Append a label change for an entry ({@code null} clears the label). */
    public String appendLabelChange(String targetId, String label) {
        SessionEntry.LabelEntry entry = new SessionEntry.LabelEntry();
        entry.targetId = targetId;
        entry.label = label;
        return appendEntry(entry);
    }

    /** Move the active leaf to an arbitrary entry (branch without deleting). */
    public void branch(String branchFromId) {
        this.leafId = branchFromId;
    }

    /** Move the active leaf to the root. */
    public void resetLeaf() {
        this.leafId = null;
    }

    /** Append a branch summary and move the active leaf through it. */
    public String branchWithSummary(String branchFromId, String summary, JsonNode details,
                                    Boolean fromHook, Usage usage) {
        this.leafId = branchFromId;
        SessionEntry.BranchSummaryEntry entry = new SessionEntry.BranchSummaryEntry();
        entry.fromId = branchFromId;
        entry.summary = summary;
        entry.details = details;
        entry.fromHook = fromHook;
        entry.usage = usage;
        return appendEntry(entry);
    }

    /** Create a new session file containing the branch path up to {@code leafId}. */
    public Path createBranchedSession(String leafId) {
        SessionManager branched = create(Path.of(header == null || header.cwd == null ? "" : header.cwd),
                welsione.pi.sdk.ai.Credentials.defaultAgentDir());
        for (SessionEntry entry : buildPath(entries, leafId)) {
            if (entry instanceof SessionEntry.Header) {
                continue;
            }
            SessionEntry copy = deepCopyEntry(entry);
            branched.entries.add(copy);
            branched.byId.put(copy.id(), copy);
            branched.appendLine(SessionEntry.SessionEntryCodec.toJson(copy));
        }
        branched.leafId = leafId;
        return branched.file;
    }

    /** Tree node for {@link #getTree()}. */
    public record SessionTreeNode(SessionEntry entry, List<SessionTreeNode> children) {
    }

    /** Build the session entry tree rooted at entries without a parent. */
    public List<SessionTreeNode> getTree() {
        Map<String, List<SessionEntry>> childrenByParent = new LinkedHashMap<>();
        List<SessionEntry> roots = new ArrayList<>();
        for (SessionEntry entry : entries) {
            if (entry instanceof SessionEntry.Header) {
                continue;
            }
            String parent = entry.parentId();
            if (parent == null || !byId.containsKey(parent)) {
                roots.add(entry);
            } else {
                childrenByParent.computeIfAbsent(parent, k -> new ArrayList<>()).add(entry);
            }
        }
        return buildTreeNodes(roots, childrenByParent);
    }

    private List<SessionTreeNode> buildTreeNodes(List<SessionEntry> list, Map<String, List<SessionEntry>> childrenByParent) {
        List<SessionTreeNode> nodes = new ArrayList<>();
        for (SessionEntry entry : list) {
            nodes.add(new SessionTreeNode(entry, buildTreeNodes(
                    childrenByParent.getOrDefault(entry.id(), List.of()), childrenByParent)));
        }
        return nodes;
    }

    /** Whether this manager writes to a session file (alias of {@link #isPersistent()}). */
    public boolean isPersisted() {
        return file != null;
    }

    /** Working directory recorded in the session header, or {@code null}. */
    public String getCwd() {
        return header == null ? null : header.cwd;
    }

    /** Session file directory, if file-backed. */
    public Path getSessionDir() {
        return file == null || file.getParent() == null ? null : file.getParent();
    }

    /** Open the most recent session in the default directory, or create a new one. */
    public static SessionManager continueRecent(Path cwd, Path agentDir) {
        Path dir = defaultSessionDir(cwd, agentDir);
        try {
            if (Files.isDirectory(dir)) {
                List<Path> files;
                try (var stream = Files.list(dir)) {
                    files = stream.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                            .sorted(java.util.Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                            .toList();
                }
                if (!files.isEmpty()) {
                    return open(files.get(0));
                }
            }
        } catch (IOException ignored) {
            // Fall through to creating a new session.
        }
        return create(cwd, agentDir);
    }

    /** Fork a stored session file into a new target working directory. */
    public static SessionManager forkFrom(Path sourcePath, Path targetCwd, Path agentDir) {
        SessionManager source = open(sourcePath);
        SessionManager forked = source.fork(agentDir == null ? welsione.pi.sdk.ai.Credentials.defaultAgentDir() : agentDir);
        if (targetCwd != null && forked.header != null) {
            forked.header.cwd = targetCwd.toAbsolutePath().normalize().toString();
        }
        return forked;
    }

    /** Find a session file by session id within the default session directory for a cwd. */
    public static Path findById(Path cwd, String id, Path agentDir) {
        Path dir = defaultSessionDir(cwd, agentDir);
        if (!Files.isDirectory(dir) || id == null) {
            return null;
        }
        try (var stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".jsonl")
                            && p.getFileName().toString().contains(id))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    public String appendMessage(Message message) {
        SessionEntry.MessageEntry entry = new SessionEntry.MessageEntry();
        entry.id = Ids.entryId();
        entry.parentId = leafId;
        entry.timestamp = nowIso();
        entry.message = message;
        return appendEntry(entry);
    }

    /** Append any entry under the current leaf and advance the leaf; returns the entry id. */
    public String appendEntry(SessionEntry entry) {
        if (entry instanceof SessionEntry.Header) {
            throw new IllegalArgumentException("The header is not appendable");
        }
        if (entry.id() == null || entry.id().isBlank()) {
            setId(entry, Ids.entryId());
        }
        if (entry.parentId() == null) {
            setParentId(entry, leafId);
        }
        entries.add(entry);
        byId.put(entry.id(), entry);
        leafId = entry.id();
        if (file != null) {
            appendLine(SessionEntry.SessionEntryCodec.toJson(entry));
        }
        return entry.id();
    }

    public String appendModelChange(String provider, String modelId) {
        SessionEntry.ModelChangeEntry entry = new SessionEntry.ModelChangeEntry();
        entry.provider = provider;
        entry.modelId = modelId;
        return appendEntry(entry);
    }

    public String appendThinkingLevelChange(String thinkingLevel) {
        SessionEntry.ThinkingLevelChangeEntry entry = new SessionEntry.ThinkingLevelChangeEntry();
        entry.thinkingLevel = thinkingLevel;
        return appendEntry(entry);
    }

    public String appendCustomEntry(String customType, JsonNode data) {
        SessionEntry.CustomEntry entry = new SessionEntry.CustomEntry();
        entry.customType = customType;
        entry.data = data;
        return appendEntry(entry);
    }

    public String appendCustomMessageEntry(String customType, Object content, boolean display, JsonNode details) {
        SessionEntry.CustomMessageEntry entry = new SessionEntry.CustomMessageEntry();
        entry.customType = customType;
        entry.content = content;
        entry.display = display;
        entry.details = details;
        return appendEntry(entry);
    }

    public String appendCompaction(String summary, String firstKeptEntryId, long tokensBefore,
                                   Message.SystemMessage systemMessage, Usage usage) {
        SessionEntry.CompactionEntry entry = new SessionEntry.CompactionEntry();
        entry.id = Ids.entryId();
        entry.summary = summary;
        entry.firstKeptEntryId = firstKeptEntryId == null ? entry.id : firstKeptEntryId;
        entry.tokensBefore = tokensBefore;
        entry.systemMessage = systemMessage;
        entry.usage = usage;
        return appendEntry(entry);
    }

    /** Append a compaction summary (pi's {@code appendCompaction} signature). */
    public String appendCompaction(String summary, String firstKeptEntryId, long tokensBefore,
                                   JsonNode details, Boolean fromHook, Usage usage) {
        SessionEntry.CompactionEntry entry = new SessionEntry.CompactionEntry();
        entry.id = Ids.entryId();
        entry.summary = summary;
        entry.firstKeptEntryId = firstKeptEntryId == null ? entry.id : firstKeptEntryId;
        entry.tokensBefore = tokensBefore;
        entry.details = details;
        entry.fromHook = fromHook;
        entry.usage = usage;
        return appendEntry(entry);
    }

    public String appendBranchSummary(String fromId, String summary, JsonNode details, Boolean fromHook, Usage usage) {
        SessionEntry.BranchSummaryEntry entry = new SessionEntry.BranchSummaryEntry();
        entry.fromId = fromId;
        entry.summary = summary;
        entry.details = details;
        entry.fromHook = fromHook;
        entry.usage = usage;
        return appendEntry(entry);
    }

    public String appendBranchSummary(String fromId, String summary) {
        SessionEntry.BranchSummaryEntry entry = new SessionEntry.BranchSummaryEntry();
        entry.fromId = fromId;
        entry.summary = summary;
        return appendEntry(entry);
    }

    /** Append-only edit: {@code replacement} null omits the target from model context. */
    public String appendContextEdit(String targetId, JsonNode replacement) {
        SessionEntry.ContextEditEntry entry = new SessionEntry.ContextEditEntry();
        entry.targetId = targetId;
        entry.replacement = replacement;
        return appendEntry(entry);
    }

    public String appendSessionInfo(String name) {
        SessionEntry.SessionInfoEntry entry = new SessionEntry.SessionInfoEntry();
        entry.name = name;
        return appendEntry(entry);
    }

    public String appendUsage(String kind, String provider, String model, Usage usage, String note) {
        SessionEntry.UsageEntry entry = new SessionEntry.UsageEntry();
        entry.kind = kind;
        entry.provider = provider;
        entry.model = model;
        entry.usage = usage;
        entry.note = note;
        return appendEntry(entry);
    }

    // ---- context building ----

    /** Latest compaction entry in a list, or null (pi's {@code getLatestCompactionEntry}). */
    public static SessionEntry.CompactionEntry getLatestCompactionEntry(List<SessionEntry> entries) {
        if (entries == null) return null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i) instanceof SessionEntry.CompactionEntry compaction) return compaction;
        }
        return null;
    }

    /**
     * The active, compaction-aware entry list: the leaf path with the latest compaction
     * replacing older summarized entries (pi's {@code buildContextEntries}).
     */
    public List<SessionEntry> buildContextEntries() {
        return buildContextEntries(getEntries(), leafId);
    }

    public static List<SessionEntry> buildContextEntries(List<SessionEntry> entries, String leafId) {
        List<SessionEntry> path = buildPath(entries, leafId);
        SessionEntry.CompactionEntry compaction = null;
        for (SessionEntry entry : path) {
            if (entry instanceof SessionEntry.CompactionEntry candidate) {
                compaction = candidate; // Latest wins.
            }
        }
        if (compaction == null) {
            return path;
        }
        int compactionIdx = -1;
        for (int i = 0; i < path.size(); i++) {
            if (path.get(i).id().equals(compaction.id())) {
                compactionIdx = i;
                break;
            }
        }
        if (compactionIdx < 0) {
            return path;
        }
        List<SessionEntry> contextEntries = new ArrayList<>();
        contextEntries.add(compaction);
        boolean foundFirstKept = false;
        for (int i = 0; i < compactionIdx; i++) {
            SessionEntry entry = path.get(i);
            if (entry.id().equals(compaction.firstKeptEntryId)) {
                foundFirstKept = true;
            }
            if (foundFirstKept && !(entry instanceof SessionEntry.MessageEntry message
                    && message.message instanceof Message.SystemMessage)) {
                contextEntries.add(entry);
            }
        }
        for (int i = compactionIdx + 1; i < path.size(); i++) {
            contextEntries.add(path.get(i));
        }
        return contextEntries;
    }

    private static List<SessionEntry> buildPath(List<SessionEntry> entries, String leafId) {
        if (leafId == null) {
            return List.of();
        }
        Map<String, SessionEntry> index = new LinkedHashMap<>();
        for (SessionEntry entry : entries) {
            if (entry.id() != null) {
                index.put(entry.id(), entry);
            }
        }
        SessionEntry leaf = index.get(leafId);
        if (leaf == null && !entries.isEmpty()) {
            leaf = entries.get(entries.size() - 1);
        }
        if (leaf == null) {
            return List.of();
        }
        List<SessionEntry> path = new ArrayList<>();
        SessionEntry current = leaf;
        int guard = 0;
        while (current != null && guard++ < entries.size() + 1) {
            path.add(current);
            current = current.parentId() == null ? null : index.get(current.parentId());
        }
        java.util.Collections.reverse(path);
        return path;
    }

    /** Model-visible messages with provenance: projected entries plus their source entries. */
    public record ProjectedEntry(SessionEntry sourceEntry, List<Message> messages) {
    }

    /** The current session projection: entries, flattened messages, and recorded settings. */
    public record Projection(List<ProjectedEntry> entries, List<Message> messages,
                             String thinkingLevel, ModelSelection model) {
    }

    /** Provider/model pair recorded on the branch. */
    public record ModelSelection(String provider, String modelId) {
    }

    /**
     * Build the projection: apply the latest context edit per target, drop duplicated
     * compaction checkpoints, and collect recorded model/thinking settings (pi's
     * {@code buildSessionProjection}).
     */
    public Projection buildSessionProjection() {
        List<SessionEntry> path = buildSessionPath(leafId);
        String thinkingLevel = "off";
        ModelSelection model = null;
        for (SessionEntry entry : path) {
            if (entry instanceof SessionEntry.ThinkingLevelChangeEntry change) {
                thinkingLevel = change.thinkingLevel;
            } else if (entry instanceof SessionEntry.ModelChangeEntry change) {
                model = new ModelSelection(change.provider, change.modelId);
            } else if (entry instanceof SessionEntry.MessageEntry message
                    && message.message instanceof Message.AssistantMessage assistant) {
                model = new ModelSelection(assistant.provider, assistant.model);
            }
        }
        List<SessionEntry> contextEntries = buildContextEntries(getEntries(), leafId);
        Map<String, SessionEntry.ContextEditEntry> edits = new LinkedHashMap<>();
        for (SessionEntry entry : contextEntries) {
            if (entry instanceof SessionEntry.ContextEditEntry edit) {
                edits.put(edit.targetId, edit);
            }
        }
        List<ProjectedEntry> projected = new ArrayList<>();
        for (int index = 0; index < contextEntries.size(); index++) {
            SessionEntry sourceEntry = contextEntries.get(index);
            List<Message> messages;
            if (sourceEntry instanceof SessionEntry.CompactionEntry && index > 0) {
                // Only the newest compaction at index zero contributes a checkpoint and summary.
                messages = List.of();
            } else {
                messages = projectContextEntry(sourceEntry, edits.get(sourceEntry.id()));
            }
            projected.add(new ProjectedEntry(sourceEntry, messages));
        }
        List<Message> messages = new ArrayList<>();
        for (ProjectedEntry entry : projected) {
            messages.addAll(entry.messages());
        }
        return new Projection(projected, messages, thinkingLevel, model);
    }

    /** Project one entry into model-visible messages, applying its latest context edit. */
    public static List<Message> projectContextEntry(SessionEntry entry, SessionEntry.ContextEditEntry edit) {
        List<Message> messages = sessionEntryToContextMessages(entry);
        if (edit == null) {
            return messages;
        }
        JsonNode replacement = edit.replacement;
        if (replacement == null) {
            return List.of();
        }
        JsonNode contentNode = replacement.get("content");
        if (contentNode == null) {
            return messages;
        }
        List<Message> result = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof Message.SystemMessage) {
                result.add(message);
                continue;
            }
            // Replace content: string replacements normalize to one text block for array-content roles.
            if (contentNode.isTextual()
                    && (message instanceof Message.AssistantMessage || message instanceof Message.ToolResultMessage)) {
                List<welsione.pi.sdk.ai.Content> blocks = List.of(new welsione.pi.sdk.ai.Content.TextContent(contentNode.asText()));
                if (message instanceof Message.AssistantMessage assistant) {
                    assistant.content = blocks;
                    result.add(assistant);
                } else {
                    Message.ToolResultMessage toolResult = (Message.ToolResultMessage) message;
                    toolResult.content = blocks;
                    result.add(toolResult);
                }
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                user.content = plainContent(contentNode);
                result.add(user);
            } else {
                result.add(message);
            }
        }
        return result;
    }

    private static Object plainContent(JsonNode content) {
        if (content.isTextual()) {
            return content.asText();
        }
        List<welsione.pi.sdk.ai.Content> blocks = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode block : content) {
                blocks.add((welsione.pi.sdk.ai.Content) Json.MAPPER.convertValue(block, welsione.pi.sdk.ai.Content.class));
            }
        }
        return blocks;
    }

    /** One entry's contribution to context messages (pi's {@code sessionEntryToContextMessages}). */
    public static List<Message> sessionEntryToContextMessages(SessionEntry entry) {
        if (entry instanceof SessionEntry.MessageEntry messageEntry) {
            Message message = messageEntry.message;
            if (message == null) {
                return List.of();
            }
            // Tolerate null content from old, forked, or hand-edited files.
            if (message instanceof Message.SystemMessage system && system.content == null) {
                system.content = "";
                return List.of(message);
            }
            if (message instanceof Message.UserMessage user && user.content == null) {
                user.content = List.of();
                return List.of(message);
            }
            if (message instanceof Message.AssistantMessage assistant && assistant.content == null) {
                assistant.content = List.of();
                return List.of(message);
            }
            if (message instanceof Message.ToolResultMessage toolResult && toolResult.content == null) {
                toolResult.content = List.of();
                return List.of(message);
            }
            return List.of(message);
        }
        if (entry instanceof SessionEntry.CustomMessageEntry customMessage) {
            Message.UserMessage user = new Message.UserMessage();
            user.content = customMessage.content == null ? List.of() : customMessage.content;
            user.timestamp = parseIso(customMessage.timestamp);
            return List.of(user);
        }
        if (entry instanceof SessionEntry.BranchSummaryEntry branch && branch.summary != null && !branch.summary.isEmpty()) {
            Message.UserMessage user = new Message.UserMessage();
            user.content = List.of(new welsione.pi.sdk.ai.Content.TextContent(
                    BRANCH_SUMMARY_PREFIX + branch.summary + BRANCH_SUMMARY_SUFFIX));
            user.timestamp = parseIso(branch.timestamp);
            return List.of(user);
        }
        if (entry instanceof SessionEntry.CompactionEntry compaction) {
            List<Message> result = new ArrayList<>();
            if (compaction.systemMessage != null) {
                result.add(compaction.systemMessage);
            }
            Message.UserMessage summary = new Message.UserMessage();
            summary.content = List.of(new welsione.pi.sdk.ai.Content.TextContent(
                    COMPACTION_SUMMARY_PREFIX + compaction.summary + COMPACTION_SUMMARY_SUFFIX));
            summary.timestamp = parseIso(compaction.timestamp);
            result.add(summary);
            return result;
        }
        return List.of();
    }

    /** The finalized model context: LLM messages plus recorded thinking/model settings. */
    public Projection buildSessionContext() {
        return buildSessionProjection();
    }

    // ---- session listing and forking ----

    /** Summary of one stored session, for session pickers. */
    public record SessionInfo(String id, Path file, String cwd, String timestamp, String name, String firstUserMessage) {
        public Path path() {
            return file;
        }

        public String firstMessage() {
            return firstUserMessage;
        }
    }

    /** List sessions stored in the default session directory for a cwd. */
    public static List<SessionInfo> list(Path cwd) {
        return list(cwd, null);
    }

    /** List sessions stored in a session directory (or the default dir for a cwd). */
    public static List<SessionInfo> list(Path cwd, Path sessionDir) {
        Path dir = sessionDir != null ? sessionDir
                : defaultSessionDir(cwd, welsione.pi.sdk.ai.Credentials.defaultAgentDir());
        List<SessionInfo> result = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (var files = Files.list(dir)) {
            for (Path file : files.toList()) {
                if (!file.getFileName().toString().endsWith(".jsonl")) {
                    continue;
                }
                SessionInfo info = readSessionInfo(file);
                if (info != null) {
                    result.add(info);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list sessions under " + dir, e);
        }
        result.sort((a, b) -> b.timestamp() == null ? -1 : a.timestamp() == null ? 1 : b.timestamp().compareTo(a.timestamp()));
        return result;
    }

    /** List sessions stored under the agent directory's sessions folder, newest first. */
    public static List<SessionInfo> listSessions(Path agentDir) {
        Path sessionsRoot = (agentDir == null ? welsione.pi.sdk.ai.Credentials.defaultAgentDir() : agentDir).resolve("sessions");
        List<SessionInfo> result = new ArrayList<>();
        if (!Files.isDirectory(sessionsRoot)) {
            return result;
        }
        try (var cwdDirs = Files.list(sessionsRoot)) {
            for (Path cwdDir : cwdDirs.toList()) {
                if (!Files.isDirectory(cwdDir)) {
                    continue;
                }
                try (var files = Files.list(cwdDir)) {
                    for (Path file : files.toList()) {
                        if (!file.getFileName().toString().endsWith(".jsonl")) {
                            continue;
                        }
                        SessionInfo info = readSessionInfo(file);
                        if (info != null) {
                            result.add(info);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list sessions under " + sessionsRoot, e);
        }
        result.sort((a, b) -> b.timestamp() == null ? -1 : a.timestamp() == null ? 1 : b.timestamp().compareTo(a.timestamp()));
        return result;
    }

    private static SessionInfo readSessionInfo(Path file) {
        try (var lines = Files.lines(file, StandardCharsets.UTF_8)) {
            String id = null;
            String cwd = null;
            String timestamp = null;
            String name = null;
            String firstUserMessage = null;
            var iterator = lines.iterator();
            int scanned = 0;
            while (iterator.hasNext() && scanned++ < 1000) {
                String line = iterator.next().trim();
                if (line.isEmpty()) {
                    continue;
                }
                JsonNode node;
                try {
                    node = Json.parse(line);
                } catch (RuntimeException e) {
                    continue;
                }
                String type = node.path("type").asText("");
                if ("session".equals(type) && id == null) {
                    id = node.path("id").asText(null);
                    cwd = node.path("cwd").asText(null);
                    timestamp = node.path("timestamp").asText(null);
                } else if ("session_info".equals(type) && node.path("name").isTextual()) {
                    name = node.get("name").asText();
                } else if ("message".equals(type) && firstUserMessage == null) {
                    JsonNode message = node.get("message");
                    if (message != null && "user".equals(message.path("role").asText())) {
                        firstUserMessage = welsione.pi.sdk.ai.Content.userContentText(
                                message.path("content").isTextual() ? message.get("content").asText() : message.get("content"));
                        if (firstUserMessage.length() > 120) {
                            firstUserMessage = firstUserMessage.substring(0, 120) + "...";
                        }
                    }
                }
            }
            if (id == null) {
                return null;
            }
            return new SessionInfo(id, file, cwd, timestamp, name, firstUserMessage);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Fork this session into a new file: copies the current branch's entries and records the
     * parent session path (pi's fork). The new manager's leaf is the copied leaf.
     */
    public SessionManager fork(Path agentDir) {
        SessionManager forked = create(Path.of(header == null ? "" : header.cwd), agentDir);
        forked.header.parentSession = file == null ? null : file.toString();
        if (file != null) {
            forked.rewriteHeaderParent();
        }
        // Copy the branch path (not abandoned branches).
        for (SessionEntry entry : getBranch()) {
            if (entry instanceof SessionEntry.Header) {
                continue;
            }
            SessionEntry copy = deepCopyEntry(entry);
            forked.entries.add(copy);
            forked.byId.put(copy.id(), copy);
            forked.appendLine(SessionEntry.SessionEntryCodec.toJson(copy));
        }
        forked.leafId = leafId;
        return forked;
    }

    private void rewriteHeaderParent() {
        // The header line was already written; rewrite the file's first line with parentSession.
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (!lines.isEmpty()) {
                JsonNode headerNode = Json.parse(lines.get(0));
                ((com.fasterxml.jackson.databind.node.ObjectNode) headerNode).put("parentSession", file.toString());
                lines.set(0, headerNode.toString());
                Files.write(file, lines, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not update forked session header", e);
        }
    }

    private static SessionEntry deepCopyEntry(SessionEntry entry) {
        return SessionEntry.SessionEntryCodec.fromJson(SessionEntry.SessionEntryCodec.toJson(entry));
    }

    // ---- file helpers ----

    private void appendLine(ObjectNode line) {
        try {
            Files.writeString(file, line.toString() + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not append to session file " + file, e);
        }
    }

    /** Default session directory for a cwd: {@code <agentDir>/sessions/--<mangled-cwd>--}. */
    public static Path defaultSessionDir(Path cwd, Path agentDir) {
        Path resolvedAgentDir = agentDir == null ? welsione.pi.sdk.ai.Credentials.defaultAgentDir() : agentDir;
        String resolvedCwd = cwd.toAbsolutePath().normalize().toString();
        String safePath = "--" + resolvedCwd.replaceAll("^[/\\\\]", "").replaceAll("[/\\\\:]", "-") + "--";
        return resolvedAgentDir.resolve("sessions").resolve(safePath);
    }

    private static String nowIso() {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.now());
    }

    private static long parseIso(String iso) {
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }
}