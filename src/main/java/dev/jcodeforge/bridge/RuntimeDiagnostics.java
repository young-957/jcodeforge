package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.process.ProcessResult;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.workspace.Workspace;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Best-effort checks for the external runtimes the agent and tools rely on:
 * Java, git and ripgrep. Used by the Settings/Runtime pane and emitted with the
 * {@code initialized} event so the UI can warn about a missing dependency early.
 */
public final class RuntimeDiagnostics {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_STREAM = 64 * 1024;

    private final ProcessRunner processRunner;
    private final ObjectMapper mapper = new ObjectMapper();

    public RuntimeDiagnostics(ProcessRunner processRunner) {
        this.processRunner = processRunner;
    }

    public ObjectNode snapshot(Workspace workspace) {
        Path workingDirectory = workspace != null ? workspace.root() : Path.of(System.getProperty("user.dir"));
        ObjectNode payload = mapper.createObjectNode();
        payload.set("java", check(workingDirectory, "java", "-version"));
        payload.set("git", check(workingDirectory, "git", "--version"));
        payload.set("ripgrep", check(workingDirectory, "rg", "--version"));
        return payload;
    }

    private ObjectNode check(Path workingDirectory, String command, String... args) {
        ObjectNode node = mapper.createObjectNode();
        java.util.List<String> commandLine = new java.util.ArrayList<>();
        commandLine.add(command);
        commandLine.addAll(java.util.Arrays.asList(args));
        try {
            ProcessResult result = processRunner.run(commandLine, workingDirectory, TIMEOUT, MAX_STREAM);
            node.put("available", result.exitCode() == 0);
            String version = result.exitCode() == 0
                    ? firstLine(result.stdout().isBlank() ? result.stderr() : result.stdout())
                    : firstLine(result.stderr());
            node.put("version", version);
            if (result.exitCode() != 0) {
                node.put("error", firstLine(result.stderr()));
            }
        } catch (RuntimeException e) {
            node.put("available", false);
            node.put("error", e.getMessage() == null ? command + " not found" : e.getMessage());
        }
        return node;
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        int newline = text.indexOf('\n');
        String first = newline >= 0 ? text.substring(0, newline) : text;
        return first.length() <= 200 ? first.trim() : first.substring(0, 200).trim();
    }
}
