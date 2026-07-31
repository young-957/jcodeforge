package dev.jcodeforge.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkspaceTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void resolvesFilesInsideWorkspace() throws IOException {
        Path root = Files.createDirectory(temporaryDirectory.resolve("root"));
        Path file = Files.writeString(root.resolve("file.txt"), "hello");
        Workspace workspace = new Workspace(root);

        assertEquals(file.toRealPath(), workspace.resolveExistingFile("file.txt"));
        assertEquals("file.txt", workspace.display(file));
    }

    @Test
    void rejectsLexicalTraversal() throws IOException {
        Path root = Files.createDirectory(temporaryDirectory.resolve("root"));
        Files.writeString(temporaryDirectory.resolve("outside.txt"), "secret");
        Workspace workspace = new Workspace(root);

        assertThrows(
                WorkspaceException.class,
                () -> workspace.resolveExistingFile("../outside.txt")
        );
    }

    @Test
    void rejectsSymlinksThatEscapeWorkspace() throws IOException {
        Path root = Files.createDirectory(temporaryDirectory.resolve("root"));
        Path outside = Files.writeString(temporaryDirectory.resolve("outside.txt"), "secret");
        Files.createSymbolicLink(root.resolve("link.txt"), outside);
        Workspace workspace = new Workspace(root);

        assertThrows(
                WorkspaceException.class,
                () -> workspace.resolveExistingFile("link.txt")
        );
    }

    @Test
    void rejectsCreatingAFileThroughAnEscapingDirectorySymlink() throws IOException {
        Path root = Files.createDirectory(temporaryDirectory.resolve("root"));
        Path outside = Files.createDirectory(temporaryDirectory.resolve("outside"));
        Files.createSymbolicLink(root.resolve("link"), outside);
        Workspace workspace = new Workspace(root);

        assertThrows(
                WorkspaceException.class,
                () -> workspace.resolveFileForWrite("link/new.txt")
        );
    }
}
