package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** An export at the element cap is read in linear time; a quadratic implementation would not finish in the bound. */
@Tag("unit")
class UiContrastPerformanceTest {

    private static final String HEAD = "{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1,\"screens\":[";

    private static byte[] export(int screens, int elementsPerScreen) {
        StringBuilder text = new StringBuilder(HEAD);
        for (int s = 0; s < screens; s++) {
            text.append(s == 0 ? "" : ",").append("{\"id\":\"s").append(s).append("\",\"elements\":[");
            for (int e = 0; e < elementsPerScreen; e++) {
                text.append(e == 0 ? "" : ",")
                        .append("{\"id\":\"e")
                        .append(e)
                        .append("\",\"kind\":\"text\",\"fg\":\"#777777\",\"bg\":\"#ffffff\",\"sizePx\":16}");
            }
            text.append("]}");
        }
        return text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenAnExportOfTheMostElementsAllowedInOneScreen_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = export(1, ExportReader.MAX_ELEMENTS);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(ExportReader.MAX_ELEMENTS, result.export().textElements());
    }

    @Test
    void givenAHundredScreensOfFiftyElements_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = export(ExportReader.MAX_SCREENS, 50);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(ExportReader.MAX_ELEMENTS, result.export().judged());
        assertEquals(ExportReader.MAX_SCREENS, result.export().screens().size());
    }

    @Test
    void givenMoreElementsThanTheCapInManyScreens_whenRead_thenTheyAreRefusedInBoundedTime() {
        byte[] bytes = export(ExportReader.MAX_SCREENS, 100);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertEquals(1, result.problems().size());
        assertEquals(ExportProblem.TOO_MANY_ITEMS, result.problems().get(0).problem());
        assertEquals("/screens/50/elements", result.problems().get(0).pointer());
    }
}
