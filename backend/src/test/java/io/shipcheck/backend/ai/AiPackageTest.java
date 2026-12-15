package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The sandbox of the modules (ModuleSandboxTest, docs/module-interface.md "Sandbox") bans every reference to
 * {@code io/shipcheck/backend/ai/AiAnalysisService} and to the package {@code io/shipcheck/backend/ai/}. That ban
 * protects nothing if the class moves, so this test ties the string of the sandbox to the real class.
 */
@Tag("unit")
class AiPackageTest {

    /** The internal name that the sandbox scanner looks for, as written in ModuleSandboxTest and SandboxScanner. */
    private static final String SANDBOX_NAME = "io/shipcheck/backend/ai/AiAnalysisService";

    @Test
    void theServiceLivesWhereTheSandboxBansIt() {
        assertEquals(SANDBOX_NAME, AiAnalysisService.class.getName().replace('.', '/'));
        assertEquals("io.shipcheck.backend.ai", AiAnalysisService.class.getPackageName());
    }

    @Test
    void everyClassOfTheAiPackageIsUnderTheBannedPrefix() {
        for (Class<?> type : new Class<?>[] {
            AiAnalysisService.class, AiPrompt.class, AiResult.class, AiConfigProvider.class, AiSecret.class, HttpChatClient.class
        }) {
            assertTrue(type.getName().replace('.', '/').startsWith("io/shipcheck/backend/ai/"), type.getName());
        }
    }
}
