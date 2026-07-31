package dev.jcodeforge.model;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

public final class CachingModelCatalog implements ModelCatalog {
    private final ModelCatalog delegate;
    private final long ttlNanos;
    private List<ModelDescriptor> cachedModels = List.of();
    private long expiresAtNanos;

    public CachingModelCatalog(ModelCatalog delegate, Duration ttl) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(ttl, "ttl");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.ttlNanos = ttl.toNanos();
    }

    @Override
    public synchronized List<ModelDescriptor> listModels() {
        long now = System.nanoTime();
        if (expiresAtNanos != 0 && now - expiresAtNanos < 0) {
            return cachedModels;
        }
        List<ModelDescriptor> loaded = List.copyOf(delegate.listModels());
        cachedModels = loaded;
        expiresAtNanos = now + ttlNanos;
        return loaded;
    }
}
