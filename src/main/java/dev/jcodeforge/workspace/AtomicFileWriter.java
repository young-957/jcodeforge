package dev.jcodeforge.workspace;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

public final class AtomicFileWriter {
    private AtomicFileWriter() {
    }

    public static void write(Path path, byte[] content) throws IOException {
        Path parent = path.getParent();
        Path temporary = Files.createTempFile(parent, "." + path.getFileName() + ".", ".jcodeforge.tmp");
        try {
            Files.write(temporary, content);
            copyPosixPermissions(path, temporary);
            try {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void copyPosixPermissions(Path source, Path target) {
        if (!Files.exists(source)) {
            return;
        }
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(source);
            Files.setPosixFilePermissions(target, permissions);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems keep their platform defaults.
        }
    }
}

