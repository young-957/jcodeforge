package dev.jcodeforge.cli;

import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.DumbTerminal;
import org.jline.terminal.impl.LineDisciplineTerminal;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalIOTest {
    @Test
    void movesTheCursorAndInsertsTextAtTheSelectedPosition() throws IOException {
        try (TerminalHarness harness = terminal("abc\u001B[DX\r")) {
            assertEquals("abXc", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void editsChineseByCodePointWithoutAddingSpaces() throws IOException {
        try (TerminalHarness harness = terminal("梳理架构\u001B[D文\r")) {
            assertEquals("梳理架文构", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void supportsHomeEndRightAndDeleteKeys() throws IOException {
        String input = "bc\u001B[Ha\u001B[Fd"
                + "\u001B[D\u001B[D\u001B[C"
                + "\u001B[3~X\r";
        try (TerminalHarness harness = terminal(input)) {
            assertEquals("abcX", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void recallsPreviousInputWithTheUpArrow() throws IOException {
        try (TerminalHarness harness = terminal("first\r\u001B[A\r")) {
            assertEquals("first", harness.io().readLine("jforge> "));
            assertEquals("first", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void navigatesDownThroughHistory() throws IOException {
        try (TerminalHarness harness = terminal(
                "first\rsecond\r\u001B[A\u001B[A\u001B[B\r"
        )) {
            assertEquals("first", harness.io().readLine("jforge> "));
            assertEquals("second", harness.io().readLine("jforge> "));
            assertEquals("second", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void excludesAuxiliaryPromptsFromHistory() throws IOException {
        try (TerminalHarness harness = terminal("temporary\r\u001B[A\r")) {
            assertEquals(
                    "temporary",
                    harness.io().readLineWithoutHistory("Select: ")
            );
            assertEquals("", harness.io().readLine("jforge> "));
        }
    }

    @Test
    void selectsMenuOptionsWithArrowKeysOrANumber() throws IOException {
        try (TerminalHarness harness = terminal("\u001B[B\r")) {
            assertEquals(
                    3,
                    harness.io().select("Choose:", List.of("one", "two", "three", "four"), 2)
            );
        }

        StringWriter output = new StringWriter();
        TerminalIO basic = new TerminalIO(
                new BufferedReader(new StringReader("invalid\n2\n")),
                new PrintWriter(output, true)
        );
        assertEquals(1, basic.select("Choose:", List.of("one", "two"), 0));
        assertTrue(output.toString().contains("Please enter a number from 1 to 2."));
    }

    @Test
    void mapsCtrlCToAnEmptyLineAndCtrlDToEndOfInput() throws IOException {
        try (TerminalIO interrupt = throwingTerminal(new UserInterruptException(""))) {
            assertEquals("", interrupt.readLine("jforge> "));
        }
        try (TerminalIO eof = throwingTerminal(new EndOfFileException())) {
            assertNull(eof.readLine("jforge> "));
        }
    }

    @Test
    void writesCleanPlainTextWhenAnsiIsUnavailable() {
        StringWriter output = new StringWriter();
        TerminalIO io = new TerminalIO(
                new BufferedReader(new StringReader("")),
                new PrintWriter(output, true)
        );

        io.print(new AttributedString("styled", AttributedStyle.DEFAULT.bold()));

        assertEquals("styled", output.toString());
        assertFalse(io.supportsAnsi());
    }

    @Test
    void writesAnsiStylesToACapableTerminal() throws IOException {
        try (TerminalHarness harness = terminal("")) {
            harness.output().reset();

            harness.io().print(
                    new AttributedString("styled", AttributedStyle.DEFAULT.bold())
            );

            String output = harness.output().toString(StandardCharsets.UTF_8);
            assertTrue(harness.io().supportsAnsi());
            assertTrue(output.contains("\u001B["));
            assertTrue(output.contains("styled"));
        }
    }

    private static TerminalHarness terminal(String input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        LineDisciplineTerminal terminal = new LineDisciplineTerminal(
                "jforge-test",
                "xterm-256color",
                output,
                StandardCharsets.UTF_8
        );
        terminal.enterRawMode();
        terminal.processInputBytes(input.getBytes(StandardCharsets.UTF_8));
        LineReader reader = LineReaderBuilder.builder()
                .terminal(terminal)
                .appName("jforge-test")
                .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
                .option(LineReader.Option.HISTORY_IGNORE_DUPS, true)
                .build();
        TerminalIO.configureEditingKeys(reader);
        return new TerminalHarness(
                new TerminalIO(reader, terminal, null, null),
                output
        );
    }

    private static TerminalIO throwingTerminal(RuntimeException failure) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Terminal terminal = new DumbTerminal(
                "jforge-test",
                "dumb",
                new java.io.ByteArrayInputStream(new byte[0]),
                output,
                StandardCharsets.UTF_8
        );
        LineReader reader = (LineReader) Proxy.newProxyInstance(
                LineReader.class.getClassLoader(),
                new Class<?>[]{LineReader.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("readLine")) {
                        throw failure;
                    }
                    return null;
                }
        );
        return new TerminalIO(reader, terminal, null, null);
    }

    private record TerminalHarness(
            TerminalIO io,
            ByteArrayOutputStream output
    ) implements AutoCloseable {
        @Override
        public void close() {
            io.close();
        }
    }
}
