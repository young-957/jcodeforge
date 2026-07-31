package dev.jcodeforge.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Resolves every filesystem path through a single workspace boundary.
 */
public final class Workspace {
    private final Path root;

    public Workspace(Path root) {
        Objects.requireNonNull(root, "root");
        try {
            this.root = root.toAbsolutePath().normalize().toRealPath();
        } catch (IOException e) {
            throw new WorkspaceException("Cannot open workspace: " + root, e);
        }
        if (!Files.isDirectory(this.root)) {
            throw new WorkspaceException("Workspace is not a directory: " + this.root);
        }
    }

    public Path root() {
        return root;
    }

    public Path resolveExisting(String userPath) {
        Path candidate = lexicalCandidate(userPath);
        try {
            Path real = candidate.toRealPath();
            requireInside(real, userPath);
            return real;
        } catch (IOException e) {
            throw new WorkspaceException("Path does not exist or cannot be opened: " + userPath, e);
        }
    }

    public Path resolveExistingFile(String userPath) {
        Path path = resolveExisting(userPath);
        if (!Files.isRegularFile(path)) {
            throw new WorkspaceException("Path is not a regular file: " + userPath);
        }
        return path;
    }

    public Path resolveDirectory(String userPath) {
        Path path = resolveExisting(userPath);
        if (!Files.isDirectory(path)) {
            throw new WorkspaceException("Path is not a directory: " + userPath);
        }
        return path;
    }

    /**
     * Resolves either an existing regular file or a new file whose parent
     * directory already exists inside the workspace.
     */
    public Path resolveFileForWrite(String userPath) {
        Path candidate = lexicalCandidate(userPath);
        if (Files.exists(candidate)) {
            Path existing = resolveExisting(userPath);
            if (!Files.isRegularFile(existing)) {
                throw new WorkspaceException("Path is not a regular file: " + userPath);
            }
            return existing;
        }

        Path parent = candidate.getParent();
        if (parent == null) {
            throw new WorkspaceException("File has no parent directory: " + userPath);
        }
        try {
            Path realParent = parent.toRealPath();
            requireInside(realParent, userPath);
            if (!Files.isDirectory(realParent)) {
                throw new WorkspaceException("Parent is not a directory: " + userPath);
            }
            return realParent.resolve(candidate.getFileName()).normalize();
        } catch (IOException e) {
            throw new WorkspaceException(
                    "Parent directory does not exist or cannot be opened: " + userPath,
                    e
            );
        }
    }

    public String display(Path path) {
        Path normalized;
        try {
            normalized = path.toRealPath();
        } catch (IOException ignored) {
            normalized = path.toAbsolutePath().normalize();
        }
        if (normalized.startsWith(root)) {
            Path relative = root.relativize(normalized);
            return relative.toString().isEmpty() ? "." : relative.toString();
        }
        return normalized.toString();
    }

    private Path lexicalCandidate(String userPath) {
        if (userPath == null || userPath.isBlank()) {
            throw new WorkspaceException("Path must not be blank");
        }
        Path raw = Path.of(userPath);
        Path candidate = (raw.isAbsolute() ? raw : root.resolve(raw)).toAbsolutePath().normalize();
        requireInside(candidate, userPath);
        return candidate;
    }

    private void requireInside(Path path, String original) {
        if (!path.startsWith(root)) {
            throw new WorkspaceException("Path escapes the workspace: " + original);
        }
    }
}
