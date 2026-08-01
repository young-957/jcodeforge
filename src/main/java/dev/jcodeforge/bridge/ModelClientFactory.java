package dev.jcodeforge.bridge;

import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.RetryingModelClient;
import dev.jcodeforge.provider.ModelProvider;
import dev.jcodeforge.provider.anthropic.AnthropicAuthMode;
import dev.jcodeforge.provider.anthropic.AnthropicConfig;
import dev.jcodeforge.provider.anthropic.AnthropicHttpModelClient;
import dev.jcodeforge.provider.openai.OpenAiCompatibleConfig;
import dev.jcodeforge.provider.openai.OpenAiCompatibleDialect;
import dev.jcodeforge.provider.openai.OpenAiCompatibleModelClient;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Builds the provider {@link ModelClient} from a {@link BridgeConfig}. The
 * default implementation constructs real HTTP clients; contract tests inject a
 * stub factory so the protocol can be exercised without network access.
 */
public interface ModelClientFactory {
    ModelClient create(BridgeConfig config);

    static ModelClientFactory defaultFactory() {
        return new DefaultModelClientFactory();
    }

    /**
     * Shared connection timeout for provider HTTP calls. Long enough for slow
     * model turns, short enough to surface a stalled provider.
     */
    Duration PROVIDER_TIMEOUT = Duration.ofMinutes(10);

    final class DefaultModelClientFactory implements ModelClientFactory {
        @Override
        public ModelClient create(BridgeConfig config) {
            Objects.requireNonNull(config, "config");
            ModelClient providerClient = switch (config.provider()) {
                case ANTHROPIC -> {
                    AnthropicAuthMode authMode = config.authMode() != null
                            ? AnthropicAuthMode.parse(config.authMode())
                            : AnthropicAuthMode.X_API_KEY;
                    URI baseUri = URI.create(config.baseUrl() != null
                            ? config.baseUrl()
                            : "https://api.anthropic.com");
                    String apiVersion = config.apiVersion() != null
                            ? config.apiVersion()
                            : "2023-06-01";
                    yield new AnthropicHttpModelClient(new AnthropicConfig(
                            config.apiKey(),
                            authMode,
                            baseUri,
                            apiVersion,
                            PROVIDER_TIMEOUT
                    ));
                }
                case OPENAI_COMPATIBLE -> {
                    URI baseUri = URI.create(config.baseUrl() != null
                            ? config.baseUrl()
                            : "https://api.openai.com/v1");
                    yield new OpenAiCompatibleModelClient(new OpenAiCompatibleConfig(
                            config.apiKey(),
                            baseUri,
                            PROVIDER_TIMEOUT
                    ));
                }
                case DEEPSEEK -> {
                    URI baseUri = URI.create(config.baseUrl() != null
                            ? config.baseUrl()
                            : "https://api.deepseek.com");
                    yield new OpenAiCompatibleModelClient(new OpenAiCompatibleConfig(
                            config.apiKey(),
                            baseUri,
                            PROVIDER_TIMEOUT,
                            OpenAiCompatibleDialect.DEEPSEEK
                    ));
                }
            };
            return new RetryingModelClient(providerClient);
        }
    }
}
