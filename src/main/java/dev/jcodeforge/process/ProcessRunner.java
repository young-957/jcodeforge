package dev.jcodeforge.process;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProcessRunner implements AutoCloseable {
    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();
    private static final int MAX_STREAM_THREADS = 16;

    private final ExecutorService streamReaders = new ThreadPoolExecutor(
            0, MAX_STREAM_THREADS,
            60L, TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            runnable -> {
                Thread thread = new Thread(
                        runnable,
                        "jforge-process-stream-" + THREAD_SEQUENCE.incrementAndGet()
                );
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.CallerRunsPolicy()
    );

    public ProcessResult run(
            List<String> command,
            Path workingDirectory,
            Duration timeout,
            int maxBytesPerStream
    ) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(timeout, "timeout");
        if (command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        if (maxBytesPerStream <= 0) {
            throw new IllegalArgumentException("maxBytesPerStream must be positive");
        }

        Process process;
        try {
            process = new ProcessBuilder(command)
                    .directory(workingDirectory.toFile())
                    .start();
        } catch (IOException e) {
            throw new ProcessExecutionException("Failed to start process: " + command.get(0), e);
        }

        Future<Capture> stdout = streamReaders.submit(() -> capture(process.getInputStream(), maxBytesPerStream));
        Future<Capture> stderr = streamReaders.submit(() -> capture(process.getErrorStream(), maxBytesPerStream));

        boolean finished;
        try {
            finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminate(process);
            throw new ProcessExecutionException("Process interrupted", e);
        }

        if (!finished) {
            terminate(process);
        }

        Capture stdoutCapture = awaitCapture(stdout);
        Capture stderrCapture = awaitCapture(stderr);
        int exitCode = finished ? process.exitValue() : -1;
        return new ProcessResult(
                exitCode,
                stdoutCapture.text(),
                stderrCapture.text(),
                !finished,
                stdoutCapture.truncated(),
                stderrCapture.truncated()
        );
    }

    @Override
    public void close() {
        streamReaders.shutdownNow();
    }

    private static Capture capture(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream kept = new ByteArrayOutputStream(Math.min(maxBytes, 8_192));
        byte[] buffer = new byte[8_192];
        int total = 0;
        boolean truncated = false;
        int count;
        while ((count = input.read(buffer)) != -1) {
            int remaining = maxBytes - total;
            if (remaining > 0) {
                int toKeep = Math.min(remaining, count);
                kept.write(buffer, 0, toKeep);
                total += toKeep;
            }
            if (count > remaining) {
                truncated = true;
            }
        }
        return new Capture(kept.toString(StandardCharsets.UTF_8), truncated);
    }

    private static Capture awaitCapture(Future<Capture> future) {
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessExecutionException("Interrupted while collecting process output", e);
        } catch (ExecutionException e) {
            throw new ProcessExecutionException("Failed to collect process output", e.getCause());
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new ProcessExecutionException("Timed out while collecting process output", e);
        }
    }

    private static void terminate(Process process) {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private record Capture(String text, boolean truncated) {
    }
}
