package dev.jcodeforge.cli;

import dev.jcodeforge.model.ReasoningEffort;
import picocli.CommandLine;

public final class ReasoningEffortConverter
        implements CommandLine.ITypeConverter<ReasoningEffort> {
    @Override
    public ReasoningEffort convert(String value) {
        return ReasoningEffort.parse(value);
    }
}
