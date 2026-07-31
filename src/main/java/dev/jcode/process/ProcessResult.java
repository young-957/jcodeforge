package dev.jcode.process;

public record ProcessResult(
        int exitCode,
        String stdout,
        String stderr,
        boolean timedOut,
        boolean stdoutTruncated,
        boolean stderrTruncated
) {
}

