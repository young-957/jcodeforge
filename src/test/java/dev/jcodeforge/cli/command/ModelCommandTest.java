package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.model.ModelDescriptor;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelCommandTest {
    @Test
    void promptsForAndSwitchesModelWhenNoArgumentIsProvided() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();
        CommandContext context = new CommandContext(
                session,
                terminal("model-b\n", output)
        );

        CommandDisposition result = new ModelCommand().execute(context, "");

        assertEquals(CommandDisposition.CONTINUE, result);
        assertEquals("model-b", session.model());
        assertTrue(output.toString().contains("Current model: model-a"));
        assertTrue(output.toString().contains("Model switched: model-a -> model-b"));
        assertTrue(output.toString().contains("Conversation history was preserved."));
    }

    @Test
    void switchesDirectlyWhenModelArgumentIsProvided() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();

        new ModelCommand().execute(
                new CommandContext(session, terminal("", output)),
                "doubao-seed-2.1-turbo"
        );

        assertEquals("doubao-seed-2.1-turbo", session.model());
    }

    @Test
    void rejectsModelIdsContainingWhitespace() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();

        new ModelCommand().execute(
                new CommandContext(session, terminal("", output)),
                "invalid model"
        );

        assertEquals("model-a", session.model());
        assertTrue(output.toString().contains("must not contain whitespace"));
    }

    @Test
    void listsCatalogModelsAndSwitchesByNumber() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();
        CommandContext context = new CommandContext(
                session,
                terminal("2\n", output),
                () -> List.of(
                        new ModelDescriptor("catalog-model", "Catalog Model", 262_144, 10)
                )
        );

        new ModelCommand().execute(context, "");

        assertEquals("catalog-model", session.model());
        assertTrue(output.toString().contains("1) model-a"));
        assertTrue(output.toString().contains("2) catalog-model"));
        assertTrue(output.toString().contains("context 262K"));
    }

    @Test
    void fallsBackToManualInputWhenCatalogFails() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();
        CommandContext context = new CommandContext(
                session,
                terminal("fallback-model\n", output),
                () -> {
                    throw new IllegalStateException("catalog unavailable");
                }
        );

        new ModelCommand().execute(context, "");

        assertEquals("fallback-model", session.model());
        assertTrue(output.toString().contains("Could not load the model catalog"));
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
            String normalized = model.trim();
            if (normalized.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("model ID must not contain whitespace");
            }
            this.model = normalized;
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
