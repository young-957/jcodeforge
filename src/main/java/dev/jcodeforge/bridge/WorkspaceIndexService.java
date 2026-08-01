package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jcodeforge.workspace.Workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Read-only workspace indexes used by the Desktop Bridge.
 *
 * <p>Keeping this on the Java side makes workspace access follow the same
 * security-scoped child process and path boundary as tools. Swift receives
 * relative paths and session summaries instead of recursively touching a
 * macOS File Provider directory from the GUI process.</p>
 */
final class WorkspaceIndexService implements AutoCloseable {
    private static final int TITLE_READ_LIMIT = 2 * 1024 * 1024;
    private static final long SCAN_TIMEOUT_SECONDS = 5;
    private static final Set<String> IGNORED_DIRECTORIES = Set.of(
            ".git", ".jcodeforge", ".jcode", ".build", "target", "build",
            "node_modules", ".idea", ".gradle"
    );

    private final ObjectMapper mapper;
    private final ExecutorService scanners = Executors.newFixedThreadPool(
            2,
            Thread.ofPlatform()
                    .daemon()
                    .name("jforge-workspace-index-", 0)
                    .factory()
    );

    WorkspaceIndexService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    List<SessionSummary> sessions(Workspace workspace) {
        return bounded("session", () -> scanSessions(workspace));
    }

    private List<SessionSummary> scanSessions(Workspace workspace) {
        Map<String, SessionSummary> byId = new HashMap<>();
        for (String stateName : List.of(".jcodeforge", ".jcode")) {
            Path directory = workspace.root().resolve(stateName).resolve("sessions");
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.jsonl")) {
                for (Path transcript : entries) {
                    if (!Files.isRegularFile(transcript, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    String filename = transcript.getFileName().toString();
                    String id = filename.substring(0, filename.length() - ".jsonl".length());
                    Instant updatedAt = Files.getLastModifiedTime(
                            transcript,
                            LinkOption.NOFOLLOW_LINKS
                    ).toInstant();
                    String title = transcriptTitle(transcript);
                    SessionSummary candidate = new SessionSummary(
                            id,
                            transcript.toAbsolutePath().normalize(),
                            updatedAt,
                            title == null ? "Session " + id : title
                    );
                    SessionSummary existing = byId.get(id);
                    if (existing == null || candidate.updatedAt().isAfter(existing.updatedAt())) {
                        byId.put(id, candidate);
                    }
                }
            } catch (IOException ignored) {
                // A damaged/unavailable state directory must not hide sessions
                // from the other compatible state directory.
            }
        }
        return byId.values().stream()
                .sorted(Comparator.comparing(SessionSummary::updatedAt).reversed())
                .toList();
    }

    List<String> files(Workspace workspace, int limit) {
        return bounded("file", () -> scanFiles(workspace, limit));
    }

    private List<String> scanFiles(Workspace workspace, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 6_000));
        List<String> paths = new ArrayList<>();
        try {
            Files.walkFileTree(workspace.root(), new FileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                    if (directory.equals(workspace.root())) {
                        return FileVisitResult.CONTINUE;
                    }
                    String name = directory.getFileName().toString();
                    if (IGNORED_DIRECTORIES.contains(name) || name.startsWith(".")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        paths.add(workspace.root().relativize(file).toString());
                    }
                    return paths.size() >= boundedLimit
                            ? FileVisitResult.TERMINATE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException error) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException error) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // Return the useful prefix gathered before an unreadable subtree.
        }
        paths.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(paths);
    }

    private <T> T bounded(String kind, Callable<T> scan) {
        final Future<T> future;
        try {
            future = scanners.submit(scan);
        } catch (RejectedExecutionException e) {
            throw new WorkspaceIndexException("Workspace " + kind + " index is unavailable", e);
        }
        try {
            return future.get(SCAN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new WorkspaceIndexException(
                    "Workspace " + kind + " index timed out while opening directories. "
                            + "Re-open the project folder or check macOS Files and Folders access.",
                    e
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new WorkspaceIndexException("Workspace " + kind + " index was interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new WorkspaceIndexException(
                    "Workspace " + kind + " index failed: " + cause.getMessage(),
                    cause
            );
        }
    }

    @Override
    public void close() {
        scanners.shutdownNow();
    }

    private String transcriptTitle(Path transcript) {
        try (InputStream input = Files.newInputStream(transcript)) {
            byte[] chunk = new byte[8 * 1024];
            ByteArrayOutputStream line = new ByteArrayOutputStream(1024);
            int totalRead = 0;
            while (totalRead < TITLE_READ_LIMIT) {
                int read = input.read(chunk, 0, Math.min(chunk.length, TITLE_READ_LIMIT - totalRead));
                if (read < 0) {
                    break;
                }
                totalRead += read;
                for (int index = 0; index < read; index++) {
                    byte current = chunk[index];
                    if (current == '\n') {
                        String title = titleFromLine(line.toByteArray());
                        if (title != null) {
                            return title;
                        }
                        line.reset();
                    } else {
                        line.write(current);
                    }
                }
            }
            return line.size() == 0 ? null : titleFromLine(line.toByteArray());
        } catch (IOException ignored) {
            return null;
        }
    }

    private String titleFromLine(byte[] lineBytes) {
        if (lineBytes.length == 0) {
            return null;
        }
        try {
            return titleFromEvent(mapper.readTree(new String(lineBytes, StandardCharsets.UTF_8)));
        } catch (RuntimeException | IOException ignored) {
            // Skip one malformed/incomplete event while indexing. Full
            // transcript validation still happens during session.resume.
            return null;
        }
    }

    private static String titleFromEvent(JsonNode event) {
        String type = event.path("type").asText("");
        if ("prompt_queue_started".equals(type)) {
            return normalizeTitle(event.path("prompt").path("text").asText(""));
        }
        if (!"message".equals(type)
                || !"user".equals(event.path("message").path("role").asText())) {
            return null;
        }
        for (JsonNode block : event.path("message").path("content")) {
            if ("text".equals(block.path("type").asText())) {
                String title = normalizeTitle(block.path("text").asText(""));
                if (title != null) {
                    return title;
                }
            }
        }
        return null;
    }

    private static String normalizeTitle(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.strip();
        int newline = trimmed.indexOf('\n');
        String oneLine = newline >= 0 ? trimmed.substring(0, newline) : trimmed;
        if (oneLine.codePointCount(0, oneLine.length()) <= 80) {
            return oneLine;
        }
        return oneLine.substring(0, oneLine.offsetByCodePoints(0, 80)) + "…";
    }

    record SessionSummary(String id, Path transcript, Instant updatedAt, String title) {
    }

    static final class WorkspaceIndexException extends RuntimeException {
        WorkspaceIndexException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
