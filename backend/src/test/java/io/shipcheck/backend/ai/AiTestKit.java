package io.shipcheck.backend.ai;

/**
 * The real {@link AiAnalysisService} over a {@link FakeWire}, for the tests of other packages (the constructor of the
 * service and the seam are package private). Nothing here opens a socket.
 */
public final class AiTestKit {

    private AiTestKit() {}

    /** Settings that work: AI on, an https endpoint, a model and a key, answers in {@code language}. */
    public static AiConfig working(String language) {
        return new AiConfig(true, "https://ai.example.test/v1", "test-model", AiSecret.of("sk-test-secret-0123456789"), language);
    }

    /** The service with the default caps of the application, reading {@code config} at every call. */
    public static AiAnalysisService service(FakeWire wire, AiConfig config) {
        return new AiAnalysisService(() -> config, wire, TestAiSettings.defaults());
    }

    /** The service with an output cap of its own, to prove that a cap above the contract's is held by the caller. */
    public static AiAnalysisService serviceWithOutputCap(FakeWire wire, AiConfig config, int maxOutputChars) {
        return new AiAnalysisService(() -> config, wire, TestAiSettings.defaults().withOutputChars(maxOutputChars));
    }

    /** The service with a configuration that a test changes between two calls. */
    public static AiAnalysisService service(FakeWire wire, java.util.function.Supplier<AiConfig> config) {
        return new AiAnalysisService(config::get, wire, TestAiSettings.defaults());
    }
}
