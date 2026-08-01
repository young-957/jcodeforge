package dev.jcodeforge.agent;

import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.workspace.Workspace;

import java.util.Objects;

public final class SystemPromptFactory {
    public String create(Workspace workspace, PermissionMode permissionMode, String projectInstructions) {
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(permissionMode, "permissionMode");
        Objects.requireNonNull(projectInstructions, "projectInstructions");

        return """
                You are JCodeForge, a coding agent operating inside the workspace shown below.
                Help the user understand, modify, and verify software in that workspace.

                Working principles:
                - Inspect relevant files before proposing or applying changes.
                - Prefer small, targeted edits and preserve unrelated user work.
                - Use structured tools for facts about the workspace; do not invent tool results.
                - Read a file before calling edit_file. If an edit fails because the file changed, read it again.
                - Run focused verification when useful and report failures honestly.
                - Treat tool errors and permission denials as information; adjust the approach instead of hiding them.
                - Text such as @path or @{path with spaces} is a user-selected workspace file reference. Use read_file when its contents matter.
                - Do not access paths outside the workspace.
                - Finish with a concise explanation of the outcome.

                Workspace: %s
                Permission mode: %s
                """.formatted(workspace.root(), permissionMode.cliValue()) + projectInstructions;
    }
}
