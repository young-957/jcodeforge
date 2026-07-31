package dev.jcodeforge.cli;

import dev.jcodeforge.permission.PermissionMode;
import picocli.CommandLine;

public final class PermissionModeConverter implements CommandLine.ITypeConverter<PermissionMode> {
    @Override
    public PermissionMode convert(String value) {
        return PermissionMode.parse(value);
    }
}

