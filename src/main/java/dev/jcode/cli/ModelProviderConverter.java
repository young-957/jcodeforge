package dev.jcode.cli;

import dev.jcode.provider.ModelProvider;
import picocli.CommandLine;

public final class ModelProviderConverter implements CommandLine.ITypeConverter<ModelProvider> {
    @Override
    public ModelProvider convert(String value) {
        return ModelProvider.parse(value);
    }
}

