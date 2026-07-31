package dev.jcodeforge.model;

import java.util.List;

@FunctionalInterface
public interface ModelCatalog {
    List<ModelDescriptor> listModels();

    static ModelCatalog empty() {
        return List::of;
    }
}
