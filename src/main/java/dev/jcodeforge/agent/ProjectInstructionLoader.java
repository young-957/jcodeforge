package dev.jcodeforge.agent;

import dev.jcodeforge.workspace.Workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class ProjectInstructionLoader {
    private static final int MAX_TOTAL_BYTES = 64 * 1024;
    private static final List<String> FILE_NAMES = List.of(
            "AGENTS.md",
            "JCODEFORGE.md",
            "JCODE.md",
            "CLAUDE.md"
    );

    public String load(Workspace workspace) {
        List<InstructionFile> files = new ArrayList<>();
        int totalBytes = 0;
        for (String fileName : FILE_NAMES) {
            Path path = workspace.root().resolve(fileName);
            if (!Files.isRegularFile(path)) {
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(path);
                if (totalBytes + bytes.length > MAX_TOTAL_BYTES) {
                    int remaining = MAX_TOTAL_BYTES - totalBytes;
                    if (remaining > 0) {
                        files.add(new InstructionFile(
                                fileName,
                                new String(bytes, 0, remaining, StandardCharsets.UTF_8)
                                        + "\n[Instructions truncated by JCodeForge]"
                        ));
                    }
                    break;
                }
                files.add(new InstructionFile(fileName, new String(bytes, StandardCharsets.UTF_8)));
                totalBytes += bytes.length;
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read project instructions: " + path, e);
            }
        }

        if (files.isEmpty()) {
            return "";
        }
        StringBuilder result = new StringBuilder("\n\nProject instructions:\n");
        for (InstructionFile file : files) {
            result.append("\n--- ").append(file.name()).append(" ---\n")
                    .append(file.content()).append('\n');
        }
        return result.toString();
    }

    private record InstructionFile(String name, String content) {
    }
}
