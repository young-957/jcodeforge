package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.process.ProcessResult;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.workspace.Workspace;

import java.time.Duration;
import java.util.List;

/**
 * Produces a unified-diff snapshot of the workspace working tree via git.
 * Phase 1 reports working-tree changes versus {@code HEAD}; attributing changes
 * to "pre-existing" versus "session-produced" is deferred to Phase 2.
 */
public final class DiffService {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_STREAM = 2 * 1024 * 1024;

    private final ProcessRunner processRunner;
    private final ObjectMapper mapper = new ObjectMapper();

    public DiffService(ProcessRunner processRunner) {
        this.processRunner = processRunner;
    }

    public ObjectNode snapshot(Workspace workspace) {
        ObjectNode payload = mapper.createObjectNode();
        if (workspace == null) {
            payload.put("error", "no workspace");
            return payload;
        }
        try {
            List<FileStatus> files = porcelainStatus(workspace);
            String diff = unifiedDiff(workspace);
            int[] totals = numstatTotals(workspace);

            ArrayNode filesNode = payload.putArray("files");
            for (FileStatus file : files) {
                ObjectNode fileNode = filesNode.addObject();
                fileNode.put("path", file.path);
                fileNode.put("status", file.status);
                if (file.oldPath != null) {
                    fileNode.put("oldPath", file.oldPath);
                }
            }
            payload.put("unifiedDiff", diff == null ? "" : diff);
            payload.put("totalAdded", totals[0]);
            payload.put("totalDeleted", totals[1]);
            payload.put("isRepository", true);
        } catch (RuntimeException e) {
            payload.put("isRepository", false);
            payload.put("error", e.getMessage() == null ? "git failed" : e.getMessage());
        }
        return payload;
    }

    private String unifiedDiff(Workspace workspace) {
        ProcessResult result = run(workspace, "git", "--no-pager", "diff", "--no-color", "HEAD");
        if (result.timedOut() || result.exitCode() != 0) {
            // Empty repository (no HEAD yet): fall back to cached + unstaged.
            ProcessResult fallback = run(workspace, "git", "--no-pager", "diff", "--no-color");
            return fallback.stdout();
        }
        return result.stdout();
    }

    private List<FileStatus> porcelainStatus(Workspace workspace) {
        ProcessResult result = run(workspace, "git", "status", "--porcelain=v1");
        List<FileStatus> files = new java.util.ArrayList<>();
        for (String line : result.stdout().split("\n")) {
            if (line.length() < 3) {
                continue;
            }
            char x = line.charAt(0);
            char y = line.charAt(1);
            String rest = line.substring(3);
            String status = statusCode(x, y);
            String oldPath = null;
            String path = rest;
            if (status.equals("renamed") && rest.contains(" -> ")) {
                int arrow = rest.indexOf(" -> ");
                oldPath = rest.substring(0, arrow);
                path = rest.substring(arrow + 4);
            }
            path = unquote(path);
            files.add(new FileStatus(path, oldPath, status));
        }
        return files;
    }

    private int[] numstatTotals(Workspace workspace) {
        ProcessResult result = run(workspace, "git", "--no-pager", "diff", "--numstat", "HEAD");
        int added = 0;
        int deleted = 0;
        for (String line : result.stdout().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 2) {
                continue;
            }
            added += parseCount(parts[0]);
            deleted += parseCount(parts[1]);
        }
        return new int[]{added, deleted};
    }

    private static int parseCount(String value) {
        if (value == null || "-".equals(value)) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String statusCode(char x, char y) {
        if (x == '?' && y == '?') {
            return "untracked";
        }
        if (x == 'A' || y == 'A') {
            return "added";
        }
        if (x == 'D' || y == 'D') {
            return "deleted";
        }
        if (x == 'R' || y == 'R') {
            return "renamed";
        }
        if (x == 'C' || y == 'C') {
            return "copied";
        }
        return "modified";
    }

    private static String unquote(String path) {
        if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
            return path.substring(1, path.length() - 1);
        }
        return path;
    }

    private ProcessResult run(Workspace workspace, String... command) {
        return processRunner.run(List.of(command), workspace.root(), TIMEOUT, MAX_STREAM);
    }

    private record FileStatus(String path, String oldPath, String status) {
    }
}
