package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** An export at the element cap is read in linear time; a quadratic implementation would not finish in the bound. */
@Tag("unit")
class LayoutStressPerformanceTest {

    private static final String HEAD = "{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1,\"layouts\":[";

    /** {@code layouts} layouts of {@code each} elements, a chain of {@code parents} deep when {@code chained}. */
    private static byte[] export(int layouts, int each, boolean interactive) {
        StringBuilder text = new StringBuilder(HEAD);
        for (int l = 0; l < layouts; l++) {
            text.append(l == 0 ? "" : ",")
                    .append("{\"screen\":\"s")
                    .append(l)
                    .append("\",\"viewport\":{\"width\":1280,\"height\":720},\"elements\":[");
            for (int e = 0; e < each; e++) {
                text.append(e == 0 ? "" : ",")
                        .append("{\"id\":\"e")
                        .append(e)
                        .append("\",\"kind\":\"button\",\"interactive\":")
                        .append(interactive)
                        .append(",\"x\":50,\"y\":50,\"w\":50,\"h\":50}");
            }
            text.append("]}");
        }
        return text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenAnExportOfTheMostElementsAllowed_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = export(10, ExportReader.MAX_ELEMENTS_PER_LAYOUT, false);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(ExportReader.MAX_ELEMENTS, result.export().elementsTotal());
    }

    /** 39 layouts of 256 interactive elements at one position (docs/layout-stress.md 8.6): the heaviest legal input. */
    @Test
    void given39LayoutsOf256InteractiveElements_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = export(39, ExportReader.MAX_INTERACTIVE_PER_LAYOUT, true);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(39 * 256, result.export().interactiveElements());
    }

    @Test
    void givenMoreElementsThanTheCapInManyLayouts_whenRead_thenTheyAreRefusedInBoundedTime() {
        byte[] bytes = export(120, 100, false);

        ExportReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> ExportReader.read(bytes));

        assertEquals(1, result.problems().size());
        assertEquals(LayoutProblem.TOO_MANY_ITEMS, result.problems().get(0).problem());
        assertEquals("/layouts/100/elements", result.problems().get(0).pointer());
    }
}
