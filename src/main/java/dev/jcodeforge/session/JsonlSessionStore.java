package dev.jcodeforge.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ContentBlock;
import dev.jcodeforge.model.RedactedThinkingBlock;
import dev.jcodeforge.model.Role;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.ThinkingBlock;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.workspace.Workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Workspace-local append-only JSONL session storage.
 */
public final class JsonlSessionStore {
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_EVENT_BYTES = 16 * 1024 * 1024;
    private static final Pattern VALID_SESSION_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,95}");
    private static final DateTimeFormatter ID_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final Path workspaceRoot;
    private final Path stateDirectory;
    private final Path sessionsDirectory;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public JsonlSessionStore(Workspace workspace) {
        this(workspace, new ObjectMapper(), Clock.systemUTC());
    }

    JsonlSessionStore(Workspace workspace, ObjectMapper objectMapper, Clock clock) {
        Objects.requireNonNull(workspace, "workspace");
        this.workspaceRoot = workspace.root();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        PreparedDirectories directories = prepareDirectories(workspaceRoot);
        this.stateDirectory = directories.stateDirectory();
        this.sessionsDirectory = directories.sessionsDirectory();
    }

    /**
     * Returns the state directory selected for this workspace. Existing JCode
     * workspaces keep using their legacy directory so sessions and history are
     * not orphaned during the rename.
     */
    public Path stateDirectory() {
        return stateDirectory;
    }

    public StoredSession start(String provider, String model) {
        requireNonBlank(provider, "provider");
        requireNonBlank(model, "model");

        for (int attempt = 0; attempt < 10; attempt++) {
            String id = generateId();
            Path transcript = transcriptPath(id);
            try {
                Files.createFile(transcript);
                applyPermissions(transcript, FILE_PERMISSIONS);
            } catch (java.nio.file.FileAlreadyExistsException ignored) {
                continue;
            } catch (IOException e) {
                throw new SessionStoreException("Cannot create session transcript: " + transcript, e);
            }

            FileSessionJournal journal = null;
            try {
                journal = new FileSessionJournal(transcript);
                Instant now = clock.instant();
                journal.started(id, now, workspaceRoot, provider, model);
                return new StoredSession(
                        new SessionState(
                                id,
                                now,
                                now,
                                transcript,
                                provider,
                                model,
                                List.of(),
                                List.of()
                        ),
                        journal,
                        false
                );
            } catch (RuntimeException e) {
                if (journal != null) {
                    journal.close();
                }
                try {
                    Files.deleteIfExists(transcript);
                } catch (IOException cleanupFailure) {
                    e.addSuppressed(cleanupFailure);
                }
                throw e;
            }
        }
        throw new SessionStoreException("Could not allocate a unique session ID");
    }

    public StoredSession resume(String sessionId) {
        Path transcript = transcriptPath(validateSessionId(sessionId));
        if (!Files.isRegularFile(transcript, LinkOption.NOFOLLOW_LINKS)) {
            throw new SessionStoreException("Session not found: " + sessionId);
        }
        try {
            applyPermissions(transcript, FILE_PERMISSIONS);
        } catch (IOException e) {
            throw new SessionStoreException(
                    "Cannot secure session transcript permissions: " + transcript,
                    e
            );
        }

        FileSessionJournal journal = new FileSessionJournal(transcript);
        try {
            TranscriptRead read = readTranscript(transcript);
            if (read.truncateOffset() >= 0) {
                journal.truncate(read.truncateOffset());
            } else if (read.needsTerminatingNewline()) {
                journal.finishLine();
            }
            SessionState loaded = read.state();
            ChatMessage recovery = interruptedToolRecovery(loaded.history());
            if (recovery == null) {
                return new StoredSession(loaded, journal, true);
            }

            journal.appendMessage(recovery);
            List<ChatMessage> repairedHistory = new ArrayList<>(loaded.history());
            repairedHistory.add(recovery);
            SessionState repaired = new SessionState(
                    loaded.id(),
                    loaded.createdAt(),
                    clock.instant(),
                    loaded.transcript(),
                    loaded.provider(),
                    loaded.model(),
                    repairedHistory,
                    loaded.queuedPrompts()
            );
            return new StoredSession(repaired, journal, true);
        } catch (RuntimeException e) {
            journal.close();
            throw e;
        }
    }

    public StoredSession resumeLatest() {
        Path latest = latestTranscript().orElseThrow(
                () -> new SessionStoreException("No saved sessions found in this workspace")
        );
        return resume(stripJsonlSuffix(latest.getFileName().toString()));
    }

    public Path sessionsDirectory() {
        return sessionsDirectory;
    }

    /**
     * Deletes one transcript while holding the same advisory lock used by an
     * open {@link SessionJournal}. A locked file is never unlinked: callers must
     * close their in-process {@link StoredSession} first, and an external CLI
     * owner produces an explicit "already open" failure.
     */
    public boolean delete(String sessionId) {
        Path transcript = transcriptPath(validateSessionId(sessionId));
        if (!Files.exists(transcript, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.isRegularFile(transcript, LinkOption.NOFOLLOW_LINKS)) {
            throw new SessionStoreException("Session transcript is not a regular file: " + transcript);
        }
        try (FileChannel channel = FileChannel.open(transcript, StandardOpenOption.WRITE)) {
            FileLock acquired;
            try {
                acquired = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                acquired = null;
            }
            if (acquired == null) {
                throw new SessionStoreException(
                        "Session is already open in another JCodeForge process: " + sessionId
                );
            }
            try (FileLock heldLock = acquired) {
                return Files.deleteIfExists(transcript);
            }
        } catch (IOException e) {
            throw new SessionStoreException("Cannot delete session transcript: " + transcript, e);
        }
    }

    private Optional<Path> latestTranscript() {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(sessionsDirectory, "*.jsonl")) {
            Path latest = null;
            Instant latestModified = Instant.MIN;
            for (Path file : files) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                Instant modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS)
                        .toInstant();
                if (latest == null
                        || modified.isAfter(latestModified)
                        || (modified.equals(latestModified)
                        && file.getFileName().toString()
                        .compareTo(latest.getFileName().toString()) > 0)) {
                    latest = file;
                    latestModified = modified;
                }
            }
            return Optional.ofNullable(latest);
        } catch (IOException e) {
            throw new SessionStoreException(
                    "Cannot inspect saved sessions: " + sessionsDirectory,
                    e
            );
        }
    }

    private TranscriptRead readTranscript(Path transcript) {
        MutableState state = new MutableState(transcript);
        long offset = 0;
        long lineStart = 0;
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        try (InputStream input = Files.newInputStream(transcript)) {
            int current;
            int lineNumber = 0;
            while ((current = input.read()) >= 0) {
                offset++;
                if (current == '\n') {
                    lineNumber++;
                    try {
                        applyEncodedLine(line.toByteArray(), state, lineNumber);
                    } catch (JsonProcessingException | CharacterCodingException e) {
                        throw corrupt(transcript, lineNumber, "invalid JSON", e);
                    }
                    line.reset();
                    lineStart = offset;
                    continue;
                }
                if (line.size() >= MAX_EVENT_BYTES) {
                    throw corrupt(
                            transcript,
                            lineNumber + 1,
                            "event exceeds the size limit",
                            null
                    );
                }
                line.write(current);
            }

            if (line.size() > 0) {
                lineNumber++;
                try {
                    applyEncodedLine(line.toByteArray(), state, lineNumber);
                    return new TranscriptRead(state.toState(), -1, true);
                } catch (JsonProcessingException | CharacterCodingException e) {
                    if (state.started) {
                        return new TranscriptRead(state.toState(), lineStart, false);
                    }
                    throw corrupt(transcript, lineNumber, "invalid final JSON event", e);
                }
            }
        } catch (IOException e) {
            throw new SessionStoreException("Cannot read session transcript: " + transcript, e);
        }

        if (!state.started) {
            throw new SessionStoreException(
                    "Session transcript has no valid session_started event: " + transcript
            );
        }
        return new TranscriptRead(state.toState(), -1, false);
    }

    private void applyEncodedLine(
            byte[] encoded,
            MutableState state,
            int lineNumber
    ) throws JsonProcessingException, CharacterCodingException {
        String line = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(encoded))
                .toString();
        if (!line.isBlank()) {
            applyEvent(objectMapper.readTree(line), state, lineNumber);
        }
    }

    private void applyEvent(JsonNode event, MutableState state, int lineNumber) {
        if (event == null || !event.isObject()) {
            throw corrupt(state.transcript, lineNumber, "event must be a JSON object", null);
        }
        int version = event.path("version").asInt(-1);
        if (version != SCHEMA_VERSION) {
            throw corrupt(
                    state.transcript,
                    lineNumber,
                    "unsupported schema version " + version,
                    null
            );
        }
        String type = requiredText(event, "type", state.transcript, lineNumber);
        Instant timestamp = requiredInstant(event, "timestamp", state.transcript, lineNumber);
        switch (type) {
            case "session_started" -> applyStarted(event, state, timestamp, lineNumber);
            case "message" -> {
                requireStarted(state, lineNumber);
                state.history.add(parseMessage(
                        event.path("message"),
                        state.transcript,
                        lineNumber
                ));
                state.updatedAt = timestamp;
            }
            case "model_changed" -> {
                requireStarted(state, lineNumber);
                state.model = requiredText(event, "model", state.transcript, lineNumber);
                state.updatedAt = timestamp;
            }
            case "cleared" -> {
                requireStarted(state, lineNumber);
                state.history.clear();
                state.queuedPrompts.clear();
                state.updatedAt = timestamp;
            }
            case "prompt_queued" -> {
                requireStarted(state, lineNumber);
                QueuedPrompt prompt = parseQueuedPrompt(
                        event.path("prompt"),
                        state.transcript,
                        lineNumber
                );
                state.queuedPrompts.removeIf(existing -> existing.id().equals(prompt.id()));
                state.queuedPrompts.add(prompt);
                state.updatedAt = timestamp;
            }
            case "prompt_queue_updated" -> {
                requireStarted(state, lineNumber);
                QueuedPrompt prompt = parseQueuedPrompt(
                        event.path("prompt"),
                        state.transcript,
                        lineNumber
                );
                int index = queuedPromptIndex(state.queuedPrompts, prompt.id());
                if (index < 0) {
                    throw corrupt(
                            state.transcript,
                            lineNumber,
                            "updated queue prompt does not exist: " + prompt.id(),
                            null
                    );
                }
                state.queuedPrompts.set(index, prompt);
                state.updatedAt = timestamp;
            }
            case "prompt_queue_removed" -> {
                requireStarted(state, lineNumber);
                String promptId = requiredText(
                        event,
                        "prompt_id",
                        state.transcript,
                        lineNumber
                );
                state.queuedPrompts.removeIf(prompt -> prompt.id().equals(promptId));
                state.updatedAt = timestamp;
            }
            case "prompt_queue_started" -> {
                requireStarted(state, lineNumber);
                QueuedPrompt prompt = parseQueuedPrompt(
                        event.path("prompt"),
                        state.transcript,
                        lineNumber
                );
                state.queuedPrompts.removeIf(queued -> queued.id().equals(prompt.id()));
                state.history.add(ChatMessage.userText(prompt.text()));
                state.updatedAt = timestamp;
            }
            case "prompt_queue_reordered" -> {
                requireStarted(state, lineNumber);
                applyQueueOrder(event.path("prompt_ids"), state, lineNumber);
                state.updatedAt = timestamp;
            }
            default -> throw corrupt(
                    state.transcript,
                    lineNumber,
                    "unknown event type '" + type + "'",
                    null
            );
        }
    }

    private void applyStarted(
            JsonNode event,
            MutableState state,
            Instant timestamp,
            int lineNumber
    ) {
        if (state.started) {
            throw corrupt(state.transcript, lineNumber, "duplicate session_started event", null);
        }
        String id = validateSessionId(
                requiredText(event, "session_id", state.transcript, lineNumber)
        );
        String expectedId = stripJsonlSuffix(state.transcript.getFileName().toString());
        if (!id.equals(expectedId)) {
            throw corrupt(
                    state.transcript,
                    lineNumber,
                    "session ID does not match transcript filename",
                    null
            );
        }
        String recordedWorkspace = requiredText(
                event,
                "workspace",
                state.transcript,
                lineNumber
        );
        if (!Path.of(recordedWorkspace).toAbsolutePath().normalize().equals(workspaceRoot)) {
            throw corrupt(
                    state.transcript,
                    lineNumber,
                    "transcript belongs to a different workspace",
                    null
            );
        }
        state.id = id;
        state.provider = requiredText(event, "provider", state.transcript, lineNumber);
        state.model = requiredText(event, "model", state.transcript, lineNumber);
        state.createdAt = timestamp;
        state.updatedAt = timestamp;
        state.started = true;
    }

    private ChatMessage parseMessage(JsonNode message, Path transcript, int lineNumber) {
        if (!message.isObject()) {
            throw corrupt(transcript, lineNumber, "message must be an object", null);
        }
        String rawRole = requiredText(message, "role", transcript, lineNumber);
        Role role = switch (rawRole) {
            case "user" -> Role.USER;
            case "assistant" -> Role.ASSISTANT;
            default -> throw corrupt(
                    transcript,
                    lineNumber,
                    "unsupported message role '" + rawRole + "'",
                    null
            );
        };
        JsonNode rawContent = message.path("content");
        if (!rawContent.isArray() || rawContent.isEmpty()) {
            throw corrupt(transcript, lineNumber, "message content must be a non-empty array", null);
        }
        List<ContentBlock> blocks = new ArrayList<>();
        for (JsonNode block : rawContent) {
            blocks.add(parseContentBlock(block, transcript, lineNumber));
        }
        return new ChatMessage(role, blocks);
    }

    private QueuedPrompt parseQueuedPrompt(JsonNode prompt, Path transcript, int lineNumber) {
        if (!prompt.isObject()) {
            throw corrupt(transcript, lineNumber, "queued prompt must be an object", null);
        }
        String id = requiredText(prompt, "id", transcript, lineNumber);
        String text = requiredText(prompt, "text", transcript, lineNumber);
        Instant createdAt = requiredInstant(prompt, "created_at", transcript, lineNumber);
        return new QueuedPrompt(id, text, createdAt);
    }

    private static void applyQueueOrder(
            JsonNode rawIds,
            MutableState state,
            int lineNumber
    ) {
        if (!rawIds.isArray() || rawIds.size() != state.queuedPrompts.size()) {
            throw corrupt(state.transcript, lineNumber, "queue order must contain every queued prompt", null);
        }
        List<QueuedPrompt> reordered = new ArrayList<>(state.queuedPrompts.size());
        for (JsonNode rawId : rawIds) {
            if (!rawId.isTextual() || rawId.asText().isBlank()) {
                throw corrupt(state.transcript, lineNumber, "queue order contains an invalid id", null);
            }
            int index = queuedPromptIndex(state.queuedPrompts, rawId.asText());
            if (index < 0 || reordered.stream().anyMatch(prompt -> prompt.id().equals(rawId.asText()))) {
                throw corrupt(state.transcript, lineNumber, "queue order contains an unknown or duplicate id", null);
            }
            reordered.add(state.queuedPrompts.get(index));
        }
        state.queuedPrompts.clear();
        state.queuedPrompts.addAll(reordered);
    }

    private static int queuedPromptIndex(List<QueuedPrompt> prompts, String id) {
        for (int i = 0; i < prompts.size(); i++) {
            if (prompts.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private ContentBlock parseContentBlock(JsonNode block, Path transcript, int lineNumber) {
        String type = requiredText(block, "type", transcript, lineNumber);
        return switch (type) {
            case "text" -> new TextBlock(
                    requiredTextAllowEmpty(block, "text", transcript, lineNumber)
            );
            case "thinking" -> new ThinkingBlock(
                    requiredTextAllowEmpty(block, "thinking", transcript, lineNumber),
                    optionalText(block, "signature")
            );
            case "redacted_thinking" -> new RedactedThinkingBlock(
                    requiredText(block, "data", transcript, lineNumber)
            );
            case "tool_call" -> {
                JsonNode input = block.get("input");
                if (input == null || !input.isObject()) {
                    throw corrupt(transcript, lineNumber, "tool input must be an object", null);
                }
                yield new ToolCallBlock(
                        requiredText(block, "id", transcript, lineNumber),
                        requiredText(block, "name", transcript, lineNumber),
                        input.deepCopy()
                );
            }
            case "tool_result" -> new ToolResultBlock(
                    requiredText(block, "tool_use_id", transcript, lineNumber),
                    requiredTextAllowEmpty(block, "content", transcript, lineNumber),
                    block.path("is_error").asBoolean(false)
            );
            default -> throw corrupt(
                    transcript,
                    lineNumber,
                    "unsupported content block '" + type + "'",
                    null
            );
        };
    }

    private static ChatMessage interruptedToolRecovery(List<ChatMessage> history) {
        if (history.isEmpty()) {
            return null;
        }
        ChatMessage last = history.get(history.size() - 1);
        if (last.role() != Role.ASSISTANT) {
            return null;
        }
        List<ToolResultBlock> interrupted = last.content().stream()
                .filter(ToolCallBlock.class::isInstance)
                .map(ToolCallBlock.class::cast)
                .map(call -> new ToolResultBlock(
                        call.id(),
                        "Tool execution was interrupted before its result was persisted. "
                                + "Do not assume the operation succeeded; inspect state before retrying.",
                        true
                ))
                .toList();
        return interrupted.isEmpty() ? null : ChatMessage.toolResults(interrupted);
    }

    private Path transcriptPath(String id) {
        Path transcript = sessionsDirectory.resolve(id + ".jsonl").normalize();
        if (!transcript.getParent().equals(sessionsDirectory)) {
            throw new SessionStoreException("Invalid session ID: " + id);
        }
        return transcript;
    }

    private String generateId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return ID_TIME.format(clock.instant()) + "-" + suffix;
    }

    private static String validateSessionId(String value) {
        if (value == null || !VALID_SESSION_ID.matcher(value).matches()) {
            throw new SessionStoreException("Invalid session ID: " + value);
        }
        return value;
    }

    private static String stripJsonlSuffix(String filename) {
        return filename.endsWith(".jsonl")
                ? filename.substring(0, filename.length() - ".jsonl".length())
                : filename;
    }

    private static PreparedDirectories prepareDirectories(Path workspaceRoot) {
        Path preferredState = workspaceRoot.resolve(".jcodeforge").normalize();
        Path legacyState = workspaceRoot.resolve(".jcode").normalize();
        Path stateDirectory = !hasPersistentState(preferredState)
                && hasPersistentState(legacyState)
                ? legacyState
                : preferredState;
        Path sessions = stateDirectory.resolve("sessions").normalize();
        try {
            ensureSafeDirectory(workspaceRoot, stateDirectory);
            ensureSafeDirectory(workspaceRoot, sessions);
            applyPermissions(stateDirectory, DIRECTORY_PERMISSIONS);
            applyPermissions(sessions, DIRECTORY_PERMISSIONS);
            return new PreparedDirectories(
                    stateDirectory.toRealPath(),
                    sessions.toRealPath()
            );
        } catch (IOException e) {
            throw new SessionStoreException("Cannot prepare session directory: " + sessions, e);
        }
    }

    private static boolean hasPersistentState(Path stateDirectory) {
        if (!Files.isDirectory(stateDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (Files.isRegularFile(
                stateDirectory.resolve("history"),
                LinkOption.NOFOLLOW_LINKS
        )) {
            return true;
        }
        Path sessions = stateDirectory.resolve("sessions");
        if (!Files.isDirectory(sessions, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(sessions, "*.jsonl")) {
            return entries.iterator().hasNext();
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void ensureSafeDirectory(Path workspaceRoot, Path directory) throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && Files.isSymbolicLink(directory)) {
            throw new SessionStoreException("Session directory must not be a symbolic link: " + directory);
        }
        Files.createDirectories(directory);
        Path real = directory.toRealPath();
        if (!real.startsWith(workspaceRoot)) {
            throw new SessionStoreException("Session directory escapes the workspace: " + directory);
        }
        if (!Files.isDirectory(real)) {
            throw new SessionStoreException("Session path is not a directory: " + directory);
        }
    }

    private static void applyPermissions(
            Path path,
            Set<PosixFilePermission> permissions
    ) throws IOException {
        try {
            // macOS File Provider backed folders can block for a long time in
            // chmod(2), even when the requested mode is already present. Read
            // first and avoid the metadata write in the common reopen/resume
            // path. Newly created files still get tightened below whenever the
            // process umask did not already produce the desired permissions.
            if (Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
                    .equals(permissions)) {
                return;
            }
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystems rely on their native owner permissions.
        }
    }

    private static void requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireStarted(MutableState state, int lineNumber) {
        if (!state.started) {
            throw corrupt(
                    state.transcript,
                    lineNumber,
                    "event appears before session_started",
                    null
            );
        }
    }

    private static String requiredText(
            JsonNode node,
            String field,
            Path transcript,
            int lineNumber
    ) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw corrupt(transcript, lineNumber, "missing text field '" + field + "'", null);
        }
        return value.asText();
    }

    private static String requiredTextAllowEmpty(
            JsonNode node,
            String field,
            Path transcript,
            int lineNumber
    ) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw corrupt(transcript, lineNumber, "missing text field '" + field + "'", null);
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : "";
    }

    private static Instant requiredInstant(
            JsonNode node,
            String field,
            Path transcript,
            int lineNumber
    ) {
        String value = requiredText(node, field, transcript, lineNumber);
        try {
            return Instant.parse(value);
        } catch (java.time.format.DateTimeParseException e) {
            throw corrupt(transcript, lineNumber, "invalid timestamp", e);
        }
    }

    private static SessionStoreException corrupt(
            Path transcript,
            int lineNumber,
            String reason,
            Throwable cause
    ) {
        String message = "Corrupt session transcript " + transcript
                + " at line " + lineNumber + ": " + reason;
        return cause == null
                ? new SessionStoreException(message)
                : new SessionStoreException(message, cause);
    }

    private final class FileSessionJournal implements SessionJournal {
        private final Path transcript;
        private final FileChannel channel;
        private final FileLock lock;
        private boolean closed;

        private FileSessionJournal(Path transcript) {
            this.transcript = transcript;
            FileChannel openedChannel = null;
            try {
                openedChannel = FileChannel.open(
                        transcript,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND
                );
                FileLock acquired;
                try {
                    acquired = openedChannel.tryLock();
                } catch (OverlappingFileLockException e) {
                    acquired = null;
                }
                if (acquired == null) {
                    openedChannel.close();
                    throw new SessionStoreException(
                            "Session is already open in another JCodeForge process: "
                                    + stripJsonlSuffix(transcript.getFileName().toString())
                    );
                }
                this.channel = openedChannel;
                this.lock = acquired;
            } catch (IOException e) {
                if (openedChannel != null && openedChannel.isOpen()) {
                    try {
                        openedChannel.close();
                    } catch (IOException closeFailure) {
                        e.addSuppressed(closeFailure);
                    }
                }
                throw new SessionStoreException("Cannot open session transcript: " + transcript, e);
            }
        }

        private void started(
                String id,
                Instant timestamp,
                Path workspace,
                String provider,
                String model
        ) {
            ObjectNode event = event("session_started", timestamp);
            event.put("session_id", id);
            event.put("workspace", workspace.toString());
            event.put("provider", provider);
            event.put("model", model);
            append(event);
        }

        @Override
        public void appendMessage(ChatMessage message) {
            Objects.requireNonNull(message, "message");
            ObjectNode event = event("message", clock.instant());
            event.set("message", encodeMessage(message));
            append(event);
        }

        @Override
        public void modelChanged(String model) {
            requireNonBlank(model, "model");
            ObjectNode event = event("model_changed", clock.instant());
            event.put("model", model);
            append(event);
        }

        @Override
        public void cleared() {
            append(event("cleared", clock.instant()));
        }

        @Override
        public void queuedPromptAdded(QueuedPrompt prompt) {
            Objects.requireNonNull(prompt, "prompt");
            ObjectNode event = event("prompt_queued", clock.instant());
            event.set("prompt", encodeQueuedPrompt(prompt));
            append(event);
        }

        @Override
        public void queuedPromptUpdated(QueuedPrompt prompt) {
            Objects.requireNonNull(prompt, "prompt");
            ObjectNode event = event("prompt_queue_updated", clock.instant());
            event.set("prompt", encodeQueuedPrompt(prompt));
            append(event);
        }

        @Override
        public void queuedPromptRemoved(String promptId) {
            requireNonBlank(promptId, "promptId");
            ObjectNode event = event("prompt_queue_removed", clock.instant());
            event.put("prompt_id", promptId);
            append(event);
        }

        @Override
        public void queuedPromptStarted(QueuedPrompt prompt) {
            Objects.requireNonNull(prompt, "prompt");
            ObjectNode event = event("prompt_queue_started", clock.instant());
            event.set("prompt", encodeQueuedPrompt(prompt));
            append(event);
        }

        @Override
        public void queuedPromptsReordered(List<String> promptIds) {
            Objects.requireNonNull(promptIds, "promptIds");
            ObjectNode event = event("prompt_queue_reordered", clock.instant());
            ArrayNode ids = event.putArray("prompt_ids");
            promptIds.forEach(ids::add);
            append(event);
        }

        private ObjectNode event(String type, Instant timestamp) {
            ObjectNode event = objectMapper.createObjectNode();
            event.put("version", SCHEMA_VERSION);
            event.put("type", type);
            event.put("timestamp", timestamp.toString());
            return event;
        }

        private ObjectNode encodeMessage(ChatMessage message) {
            ObjectNode encoded = objectMapper.createObjectNode();
            encoded.put("role", message.role().apiValue());
            ArrayNode content = encoded.putArray("content");
            for (ContentBlock block : message.content()) {
                content.add(encodeContentBlock(block));
            }
            return encoded;
        }

        private ObjectNode encodeQueuedPrompt(QueuedPrompt prompt) {
            ObjectNode encoded = objectMapper.createObjectNode();
            encoded.put("id", prompt.id());
            encoded.put("text", prompt.text());
            encoded.put("created_at", prompt.createdAt().toString());
            return encoded;
        }

        private ObjectNode encodeContentBlock(ContentBlock block) {
            ObjectNode encoded = objectMapper.createObjectNode();
            if (block instanceof TextBlock text) {
                encoded.put("type", "text");
                encoded.put("text", text.text());
            } else if (block instanceof ThinkingBlock thinking) {
                encoded.put("type", "thinking");
                encoded.put("thinking", thinking.thinking());
                encoded.put("signature", thinking.signature());
            } else if (block instanceof RedactedThinkingBlock redacted) {
                encoded.put("type", "redacted_thinking");
                encoded.put("data", redacted.data());
            } else if (block instanceof ToolCallBlock call) {
                encoded.put("type", "tool_call");
                encoded.put("id", call.id());
                encoded.put("name", call.name());
                encoded.set("input", call.input());
            } else if (block instanceof ToolResultBlock result) {
                encoded.put("type", "tool_result");
                encoded.put("tool_use_id", result.toolUseId());
                encoded.put("content", result.content());
                encoded.put("is_error", result.error());
            } else {
                throw new IllegalArgumentException(
                        "Unsupported session content block: " + block.getClass().getName()
                );
            }
            return encoded;
        }

        private synchronized void append(ObjectNode event) {
            if (closed) {
                throw new SessionStoreException("Session journal is closed: " + transcript);
            }
            final byte[] line;
            try {
                line = (objectMapper.writeValueAsString(event) + "\n")
                        .getBytes(StandardCharsets.UTF_8);
            } catch (JsonProcessingException e) {
                throw new SessionStoreException("Cannot encode session event", e);
            }
            try {
                ByteBuffer buffer = ByteBuffer.wrap(line);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            } catch (IOException e) {
                throw new SessionStoreException(
                        "Cannot append session transcript: " + transcript,
                        e
                );
            }
        }

        private synchronized void truncate(long size) {
            if (closed) {
                throw new SessionStoreException("Session journal is closed: " + transcript);
            }
            try {
                channel.truncate(size);
                channel.force(true);
            } catch (IOException e) {
                throw new SessionStoreException(
                        "Cannot repair truncated session transcript: " + transcript,
                        e
                );
            }
        }

        private synchronized void finishLine() {
            if (closed) {
                throw new SessionStoreException("Session journal is closed: " + transcript);
            }
            try {
                channel.write(ByteBuffer.wrap(new byte[]{'\n'}));
                channel.force(true);
            } catch (IOException e) {
                throw new SessionStoreException(
                        "Cannot repair session transcript line ending: " + transcript,
                        e
                );
            }
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                lock.release();
            } catch (IOException ignored) {
                // Releasing the file lock on close is best-effort; the channel
                // close below will release it anyway.
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // Closing the transcript channel on shutdown is best-effort.
            }
        }
    }

    private static final class MutableState {
        private final Path transcript;
        private final List<ChatMessage> history = new ArrayList<>();
        private final List<QueuedPrompt> queuedPrompts = new ArrayList<>();
        private boolean started;
        private String id;
        private Instant createdAt;
        private Instant updatedAt;
        private String provider;
        private String model;

        private MutableState(Path transcript) {
            this.transcript = transcript;
        }

        private SessionState toState() {
            return new SessionState(
                    id,
                    createdAt,
                    updatedAt,
                    transcript,
                    provider,
                    model,
                    history,
                    queuedPrompts
            );
        }
    }

    private record TranscriptRead(
            SessionState state,
            long truncateOffset,
            boolean needsTerminatingNewline
    ) {
    }

    private record PreparedDirectories(
            Path stateDirectory,
            Path sessionsDirectory
    ) {
    }
}
