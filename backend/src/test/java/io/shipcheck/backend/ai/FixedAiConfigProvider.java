package io.shipcheck.backend.ai;

/** The settings of the user as a test says they are; the test may change them between two calls. */
final class FixedAiConfigProvider implements AiConfigProvider {

    volatile AiConfig config;

    FixedAiConfigProvider(AiConfig config) {
        this.config = config;
    }

    static AiConfig working(String baseUrl) {
        return new AiConfig(true, baseUrl, "test-model", AiSecret.of("sk-test-secret-0123456789"), "pt-BR");
    }

    @Override
    public AiConfig current() {
        return config;
    }
}
