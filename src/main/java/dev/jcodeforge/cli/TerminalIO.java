package dev.jcodeforge.cli;

import org.jline.reader.Binding;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.Reference;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.history.DefaultHistory;
import org.jline.keymap.KeyMap;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.AttributedString;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class TerminalIO implements AutoCloseable {
    private static final Set<PosixFilePermission> HISTORY_PERMISSIONS = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final BufferedReader input;
    private final PrintWriter output;
    private final LineReader lineReader;
    private final Terminal jlineTerminal;
    private final DefaultHistory history;
    private final Path historyFile;

    public TerminalIO(BufferedReader input, PrintWriter output) {
        this.input = Objects.requireNonNull(input, "input");
        this.output = Objects.requireNonNull(output, "output");
        this.lineReader = null;
        this.jlineTerminal = null;
        this.history = null;
        this.historyFile = null;
    }

    TerminalIO(
            LineReader lineReader,
            Terminal jlineTerminal,
            DefaultHistory history,
            Path historyFile
    ) {
        this.input = null;
        this.lineReader = Objects.requireNonNull(lineReader, "lineReader");
        this.jlineTerminal = Objects.requireNonNull(jlineTerminal, "jlineTerminal");
        this.output = jlineTerminal.writer();
        this.history = history;
        this.historyFile = historyFile;
    }

    public static TerminalIO system(Path historyFile) {
        Objects.requireNonNull(historyFile, "historyFile");
        if (System.console() == null) {
            return basicSystem();
        }

        Terminal terminal = null;
        try {
            terminal = TerminalBuilder.builder()
                    .system(true)
                    .build();
            if (Terminal.TYPE_DUMB.equals(terminal.getType())) {
                terminal.close();
                return basicSystem();
            }

            Path securedHistory = null;
            try {
                securedHistory = secureHistoryFile(historyFile);
            } catch (IOException e) {
                System.err.println(
                        "[warning] Persistent input history is unavailable; "
                                + "line editing will continue in memory: " + safeMessage(e)
                );
            }
            DefaultHistory history = new DefaultHistory();
            LineReaderBuilder readerBuilder = LineReaderBuilder.builder()
                    .terminal(terminal)
                    .appName("jforge")
                    .history(history)
                    .variable(LineReader.HISTORY_SIZE, 1_000)
                    .variable(LineReader.HISTORY_FILE_SIZE, 2_000)
                    .option(LineReader.Option.AUTO_FRESH_LINE, true)
                    .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
                    .option(LineReader.Option.HISTORY_IGNORE_DUPS, true)
                    .option(LineReader.Option.HISTORY_BEEP, false);
            if (securedHistory != null) {
                readerBuilder.variable(LineReader.HISTORY_FILE, securedHistory);
            }
            LineReader reader = readerBuilder.build();
            configureEditingKeys(reader);
            return new TerminalIO(reader, terminal, history, securedHistory);
        } catch (IOException | RuntimeException e) {
            if (terminal != null) {
                try {
                    terminal.close();
                } catch (IOException closeFailure) {
                    e.addSuppressed(closeFailure);
                }
            }
            System.err.println(
                    "[warning] Advanced terminal editing is unavailable; "
                            + "falling back to basic line input: " + safeMessage(e)
            );
            return basicSystem();
        }
    }

    public static TerminalIO basicSystem() {
        return new TerminalIO(
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                new PrintWriter(System.out, true, StandardCharsets.UTF_8)
        );
    }

    public String readLine(String prompt) {
        return readLine(prompt, true);
    }

    public String readLineWithoutHistory(String prompt) {
        return readLine(prompt, false);
    }

    /**
     * Displays a small numbered menu. Capable terminals can select with the
     * arrow keys and Enter; redirected/basic input falls back to a number.
     * Returns {@code -1} when the user presses Ctrl-C/Ctrl-D or input ends.
     */
    public int select(String prompt, List<String> options, int defaultIndex) {
        Objects.requireNonNull(prompt, "prompt");
        List<String> choices = List.copyOf(Objects.requireNonNull(options, "options"));
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("options must not be empty");
        }
        if (choices.size() > 9) {
            throw new IllegalArgumentException("select supports at most 9 options");
        }
        if (defaultIndex < 0 || defaultIndex >= choices.size()) {
            throw new IllegalArgumentException("defaultIndex is outside the options");
        }

        println(prompt);
        for (int index = 0; index < choices.size(); index++) {
            println("  " + (index + 1) + ". " + choices.get(index));
        }
        if (lineReader != null && supportsAnsi()) {
            return selectWithArrowKeys(choices, defaultIndex);
        }
        return selectWithNumber(choices.size(), defaultIndex);
    }

    private String readLine(String prompt, boolean addToHistory) {
        if (lineReader != null) {
            Object previousHistorySetting = null;
            if (!addToHistory) {
                previousHistorySetting = lineReader.getVariable(LineReader.DISABLE_HISTORY);
                lineReader.setVariable(LineReader.DISABLE_HISTORY, true);
            }
            try {
                return lineReader.readLine(prompt);
            } catch (UserInterruptException e) {
                return "";
            } catch (EndOfFileException e) {
                return null;
            } finally {
                if (!addToHistory) {
                    lineReader.setVariable(
                            LineReader.DISABLE_HISTORY,
                            previousHistorySetting == null ? false : previousHistorySetting
                    );
                }
            }
        }

        output.print(prompt);
        output.flush();
        try {
            return Objects.requireNonNull(input, "basic input").readLine();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read terminal input", e);
        }
    }

    private int selectWithArrowKeys(List<String> options, int defaultIndex) {
        int selected = defaultIndex;
        Attributes previous = jlineTerminal.enterRawMode();
        try {
            renderSelection(options, selected, defaultIndex);
            while (true) {
                int character = jlineTerminal.reader().read();
                if (character < 0 || character == 3 || character == 4) {
                    output.println();
                    output.flush();
                    return -1;
                }
                if (character == '\r' || character == '\n') {
                    output.println();
                    output.flush();
                    return selected;
                }
                if (character >= '1' && character < '1' + options.size()) {
                    selected = character - '1';
                    renderSelection(options, selected, defaultIndex);
                    output.println();
                    output.flush();
                    return selected;
                }
                if (character != 27) {
                    continue;
                }

                int prefix = jlineTerminal.reader().read(150);
                if (prefix != '[' && prefix != 'O') {
                    continue;
                }
                int direction = jlineTerminal.reader().read(150);
                if (direction == 'A') {
                    selected = Math.floorMod(selected - 1, options.size());
                    renderSelection(options, selected, defaultIndex);
                } else if (direction == 'B') {
                    selected = (selected + 1) % options.size();
                    renderSelection(options, selected, defaultIndex);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read terminal selection", e);
        } finally {
            jlineTerminal.setAttributes(previous);
        }
    }

    private int selectWithNumber(int optionCount, int defaultIndex) {
        while (true) {
            String answer = readLineWithoutHistory(
                    "Select [1-" + optionCount + ", default " + (defaultIndex + 1) + "]: "
            );
            if (answer == null) {
                return -1;
            }
            String normalized = answer.trim();
            if (normalized.isEmpty()) {
                return defaultIndex;
            }
            try {
                int selected = Integer.parseInt(normalized) - 1;
                if (selected >= 0 && selected < optionCount) {
                    return selected;
                }
            } catch (NumberFormatException ignored) {
                // Print one clear correction and ask again.
            }
            println("Please enter a number from 1 to " + optionCount + ".");
        }
    }

    private void renderSelection(List<String> options, int selected, int defaultIndex) {
        output.print("\r\033[2KSelect with ↑/↓ and Enter, or press 1-"
                + options.size() + " [default " + (defaultIndex + 1) + "]: "
                + (selected + 1) + ". " + options.get(selected));
        output.flush();
    }

    public void print(String text) {
        output.print(text);
        output.flush();
    }

    public void print(AttributedString text) {
        Objects.requireNonNull(text, "text");
        output.print(supportsAnsi() ? text.toAnsi(jlineTerminal) : text.toString());
        output.flush();
    }

    public void println(String text) {
        output.println(text);
        output.flush();
    }

    int width() {
        if (jlineTerminal == null || jlineTerminal.getWidth() <= 0) {
            return 100;
        }
        return jlineTerminal.getWidth();
    }

    boolean supportsAnsi() {
        return jlineTerminal != null && !Terminal.TYPE_DUMB.equals(jlineTerminal.getType());
    }

    @Override
    public void close() {
        if (history != null && historyFile != null) {
            try {
                history.save();
            } catch (IOException e) {
                System.err.println("[warning] Could not save JCodeForge input history: " + safeMessage(e));
            }
        }
        if (historyFile != null) {
            try {
                applyHistoryPermissions(historyFile);
            } catch (IOException e) {
                System.err.println(
                        "[warning] Could not secure JCodeForge input history: " + safeMessage(e)
                );
            }
        }
        if (jlineTerminal != null) {
            try {
                jlineTerminal.close();
            } catch (IOException e) {
                System.err.println("[warning] Could not restore terminal state: " + safeMessage(e));
            }
        }
    }

    private static Path secureHistoryFile(Path historyFile) throws IOException {
        Path normalized = historyFile.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException("History directory does not exist: " + parent);
        }
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(normalized)
                    || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("History path must be a regular file: " + normalized);
            }
        } else {
            Files.createFile(normalized);
        }
        applyHistoryPermissions(normalized);
        return normalized;
    }

    static void configureEditingKeys(LineReader reader) {
        KeyMap<Binding> keys = reader.getKeyMaps().get(LineReader.MAIN);
        if (keys == null) {
            return;
        }
        bind(keys, LineReader.BACKWARD_CHAR, "\033[D", "\033OD");
        bind(keys, LineReader.FORWARD_CHAR, "\033[C", "\033OC");
        bind(keys, LineReader.UP_HISTORY, "\033[A", "\033OA");
        bind(keys, LineReader.DOWN_HISTORY, "\033[B", "\033OB");
        bind(keys, LineReader.BEGINNING_OF_LINE, "\033[H", "\033OH", "\033[1~", "\033[7~");
        bind(keys, LineReader.END_OF_LINE, "\033[F", "\033OF", "\033[4~", "\033[8~");
        bind(keys, LineReader.DELETE_CHAR, "\033[3~");
    }

    private static void bind(KeyMap<Binding> keys, String widget, String... sequences) {
        keys.bind(new Reference(widget), sequences);
    }

    private static void applyHistoryPermissions(Path historyFile) throws IOException {
        try {
            Files.setPosixFilePermissions(historyFile, HISTORY_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystems rely on their native owner permissions.
        }
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName()
                : message;
    }
}
