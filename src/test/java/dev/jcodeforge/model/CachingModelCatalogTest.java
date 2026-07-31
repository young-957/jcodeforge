package dev.jcodeforge.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CachingModelCatalogTest {
    @Test
    void cachesSuccessfulCatalogLoads() {
        AtomicInteger loads = new AtomicInteger();
        ModelCatalog delegate = () -> {
            loads.incrementAndGet();
            return List.of(new ModelDescriptor("model-a", "Model A", 100, 1));
        };
        CachingModelCatalog catalog = new CachingModelCatalog(delegate, Duration.ofMinutes(5));

        assertEquals("model-a", catalog.listModels().get(0).id());
        assertEquals("model-a", catalog.listModels().get(0).id());

        assertEquals(1, loads.get());
    }
}
