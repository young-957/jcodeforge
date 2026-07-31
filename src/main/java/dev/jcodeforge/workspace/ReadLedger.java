package dev.jcodeforge.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records the exact file version seen by the agent before an edit.
 */
public final class ReadLedger {
    private final Map<Path, Fingerprint> fingerprints = new ConcurrentHashMap<>();

    public void record(Path path, byte[] content) {
        fingerprints.put(canonical(path), Fingerprint.from(content));
    }

    public void requireCurrent(Path path) {
        Path canonical = canonical(path);
        Fingerprint expected = fingerprints.get(canonical);
        if (expected == null) {
            throw new WorkspaceException(
                    "Refusing to edit " + path.getFileName() + ": read_file must read it first"
            );
        }
        try {
            Fingerprint actual = Fingerprint.from(Files.readAllBytes(canonical));
            if (!expected.equals(actual)) {
                throw new WorkspaceException(
                        "Refusing to edit " + path.getFileName()
                                + ": the file changed after it was read; read it again"
                );
            }
        } catch (IOException e) {
            throw new WorkspaceException("Cannot verify file before editing: " + path, e);
        }
    }

    public void forgetAll() {
        fingerprints.clear();
    }

    private static Path canonical(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            throw new WorkspaceException("Cannot resolve file: " + path, e);
        }
    }

    private record Fingerprint(int length, String sha256) {
        private static Fingerprint from(byte[] content) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                return new Fingerprint(content.length, HexFormat.of().formatHex(digest.digest(content)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is not available", e);
            }
        }
    }
}

