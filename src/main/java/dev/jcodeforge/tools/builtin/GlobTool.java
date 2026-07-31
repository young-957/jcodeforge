package dev.jcodeforge.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.tools.JsonInputs;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class GlobTool implements Tool {
    private static final Set<String> IGNORED_DIRECTORIES =
            Set.of(".git", ".idea", ".jcodeforge", ".jcode", "build", "target");
    private static final ToolSpec SPEC = createSpec();

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.READ_ONLY;
    }

    @Override
    public ToolExecutionResult execute(JsonNode input, ToolContext context) {
        try {
            String pattern = JsonInputs.requiredText(input, "pattern");
            String userPath = JsonInputs.optionalText(input, "path", ".");
            int maxResults = JsonInputs.optionalInt(input, "max_results", 200, 1, 2_000);
            Path base = context.workspace().resolveDirectory(userPath);

            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
            PathMatcher rootFallback = pattern.startsWith("**/")
                    ? FileSystems.getDefault().getPathMatcher("glob:" + pattern.substring(3))
                    : null;
            List<Path> matches = new ArrayList<>();
            boolean[] truncated = {false};

            java.nio.file.Files.walkFileTree(base, new FileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(base) && IGNORED_DIRECTORIES.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    Path relative = base.relativize(file);
                    if (matcher.matches(relative)
                            || (rootFallback != null && relative.getNameCount() == 1
                            && rootFallback.matches(relative))) {
                        if (matches.size() >= maxResults) {
                            truncated[0] = true;
                            return FileVisitResult.TERMINATE;
                        }
                        matches.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });

            matches.sort(Comparator.comparing(context.workspace()::display));
            StringBuilder output = new StringBuilder();
            for (Path match : matches) {
                output.append(context.workspace().display(match)).append('\n');
            }
            if (matches.isEmpty()) {
                output.append("No files matched.");
            } else if (truncated[0]) {
                output.append("… results truncated at ").append(maxResults).append('\n');
            }
            return ToolExecutionResult.success(output.toString());
        } catch (IllegalArgumentException | IOException e) {
            return ToolExecutionResult.error(e.getMessage());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Find files matching " + input.path("pattern").asText("<missing pattern>");
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "pattern", ToolSchemas.stringProperty(
                "Java glob pattern such as **/*.java or src/**."
        ));
        ToolSchemas.addProperty(schema, "path", ToolSchemas.stringProperty(
                "Optional directory relative to the workspace; defaults to the workspace root."
        ));
        ToolSchemas.addProperty(schema, "max_results", ToolSchemas.integerProperty(
                "Maximum number of paths to return.", 1, 2_000
        ));
        ToolSchemas.require(schema, "pattern");
        return new ToolSpec(
                "glob",
                "Find files by glob pattern under the workspace. Common build and VCS directories are skipped.",
                schema
        );
    }
}
