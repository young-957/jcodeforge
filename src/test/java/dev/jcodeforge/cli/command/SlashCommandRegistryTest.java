package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlashCommandRegistryTest {
    @Test
    void dispatchesAliasesCaseInsensitivelyAndPreservesArguments() {
        AtomicReference<String> capturedArguments = new AtomicReference<>();
        SlashCommand command = new SlashCommand() {
            @Override
            public String name() {
                return "example";
            }

            @Override
            public List<String> aliases() {
                return List.of("ex");
            }

            @Override
            public String usage() {
                return "/example [value]";
            }

            @Override
            public String description() {
                return "Test command.";
            }

            @Override
            public CommandDisposition execute(CommandContext context, String arguments) {
                capturedArguments.set(arguments);
                return CommandDisposition.EXIT;
            }
        };
        SlashCommandRegistry registry = new SlashCommandRegistry().register(command);

        CommandDisposition result = registry.execute(
                "/EX   alpha beta",
                new CommandContext(new FakeSession(), terminal("", new StringWriter()))
        );

        assertEquals(CommandDisposition.EXIT, result);
        assertEquals("alpha beta", capturedArguments.get());
    }

    @Test
    void reportsUnknownCommandsWithoutSendingThemToTheModel() {
        StringWriter output = new StringWriter();
        SlashCommandRegistry registry = new SlashCommandRegistry();

        CommandDisposition result = registry.execute(
                "/missing",
                new CommandContext(new FakeSession(), terminal("", output))
        );

        assertEquals(CommandDisposition.CONTINUE, result);
        assertTrue(output.toString().contains("Unknown command: /missing"));
    }

    private static TerminalIO terminal(String input, StringWriter output) {
        return new TerminalIO(
                new BufferedReader(new StringReader(input)),
                new PrintWriter(output, true)
        );
    }

    private static final class FakeSession implements SessionControl {
        private String model = "model-a";

        @Override
        public String model() {
            return model;
        }

        @Override
        public void switchModel(String model) {
            this.model = model;
        }

        @Override
        public void clear() {
        }

        @Override
        public int messageCount() {
            return 0;
        }
    }
}
