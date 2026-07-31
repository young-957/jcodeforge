package dev.jcodeforge.cli.command;

import dev.jcodeforge.model.ModelDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ModelCommand implements SlashCommand {
    @Override
    public String name() {
        return "model";
    }

    @Override
    public String usage() {
        return "/model [model-id]";
    }

    @Override
    public String description() {
        return "Show or switch the model for this session.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        String requestedModel = arguments;
        if (requestedModel.isEmpty()) {
            requestedModel = selectModel(context);
        }
        if (requestedModel == null || requestedModel.isBlank()) {
            context.terminal().println("Model unchanged.");
            return CommandDisposition.CONTINUE;
        }

        String previousModel = context.session().model();
        try {
            context.session().switchModel(requestedModel);
        } catch (IllegalArgumentException e) {
            context.terminal().println("Unable to switch model: " + e.getMessage());
            return CommandDisposition.CONTINUE;
        }

        String currentModel = context.session().model();
        if (previousModel.equals(currentModel)) {
            context.terminal().println("Model unchanged: " + currentModel);
        } else {
            context.terminal().println(
                    "Model switched: " + previousModel + " -> " + currentModel
            );
            context.terminal().println("Conversation history was preserved.");
        }
        return CommandDisposition.CONTINUE;
    }

    private String selectModel(CommandContext context) {
        String currentModel = context.session().model();
        context.terminal().println("Current model: " + currentModel);
        context.terminal().println("Fetching available tool-capable models...");

        List<ModelDescriptor> discovered;
        try {
            discovered = context.modelCatalog().listModels();
        } catch (RuntimeException e) {
            context.terminal().println(
                    "Could not load the model catalog: " + safeMessage(e)
            );
            return promptForManualModel(context);
        }

        List<ModelDescriptor> models = withCurrentModelFirst(currentModel, discovered);
        if (models.size() == 1 && discovered.isEmpty()) {
            context.terminal().println("The provider returned an empty model catalog.");
            return promptForManualModel(context);
        }

        context.terminal().println("Available models:");
        for (int index = 0; index < models.size(); index++) {
            ModelDescriptor model = models.get(index);
            StringBuilder line = new StringBuilder()
                    .append("  ")
                    .append(index + 1)
                    .append(") ")
                    .append(model.id());
            if (model.id().equals(currentModel)) {
                line.append("  [current]");
            }
            if (!model.displayName().equals(model.id())) {
                line.append(" — ").append(model.displayName());
            }
            if (model.contextWindow() > 0) {
                line.append(" · context ").append(formatTokenCount(model.contextWindow()));
            }
            context.terminal().println(line.toString());
        }
        context.terminal().println("  m) Enter a model ID manually");

        while (true) {
            String selection = context.terminal().readLineWithoutHistory(
                    "Select a model (press Enter to keep current): "
            );
            if (selection == null || selection.isBlank()) {
                return null;
            }
            if (selection.equalsIgnoreCase("m")) {
                return promptForManualModel(context);
            }
            try {
                int selectedIndex = Integer.parseInt(selection.trim()) - 1;
                if (selectedIndex >= 0 && selectedIndex < models.size()) {
                    return models.get(selectedIndex).id();
                }
            } catch (NumberFormatException ignored) {
                // A model ID is also accepted directly for a forgiving CLI.
                if (!selection.chars().anyMatch(Character::isWhitespace)) {
                    return selection;
                }
            }
            context.terminal().println(
                    "Choose 1-" + models.size() + ", m, or press Enter to cancel."
            );
        }
    }

    private static List<ModelDescriptor> withCurrentModelFirst(
            String currentModel,
            List<ModelDescriptor> discovered
    ) {
        Map<String, ModelDescriptor> unique = new LinkedHashMap<>();
        ModelDescriptor currentDescriptor = discovered.stream()
                .filter(model -> model.id().equals(currentModel))
                .findFirst()
                .orElseGet(() -> new ModelDescriptor(
                        currentModel,
                        "Current configuration",
                        0,
                        Long.MAX_VALUE
                ));
        unique.put(currentModel, currentDescriptor);
        for (ModelDescriptor model : discovered) {
            unique.putIfAbsent(model.id(), model);
        }
        return new ArrayList<>(unique.values());
    }

    private static String promptForManualModel(CommandContext context) {
        return context.terminal().readLineWithoutHistory(
                "Model ID (press Enter to cancel): "
        );
    }

    private static String formatTokenCount(long tokens) {
        if (tokens >= 1_000_000 && tokens % 1_000_000 == 0) {
            return (tokens / 1_000_000) + "M";
        }
        if (tokens >= 1_000) {
            return Math.round(tokens / 1_000.0) + "K";
        }
        return Long.toString(tokens);
    }

    private static String safeMessage(RuntimeException error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName()
                : message;
    }
}
