package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The geometry of docs/layout-stress.md section 3: half-open rectangles, the intersection and its area, and the permille
 * that is rounded down and limited. Every result is compared with a count of pixels on small rectangles and with
 * {@link BigInteger} at the ends of the ranges.
 */
@Tag("unit")
class GeometryTest {

    private static long pixels(Rect a, Rect b) {
        long count = 0;
        for (int x = -40; x < 60; x++) {
            for (int y = -40; y < 60; y++) {
                boolean inA = x >= a.x() && x < a.x() + a.w() && y >= a.y() && y < a.y() + a.h();
                boolean inB = x >= b.x() && x < b.x() + b.w() && y >= b.y() && y < b.y() + b.h();
                count += inA && inB ? 1 : 0;
            }
        }
        return count;
    }

    @Test
    void givenRandomSmallRectangles_whenIntersected_thenTheAreaIsTheNumberOfSharedPixels() {
        Random random = new Random(20261218L);
        for (int i = 0; i < 4000; i++) {
            Rect a = new Rect(random.nextInt(41) - 10, random.nextInt(41) - 10, random.nextInt(21), random.nextInt(21));
            Rect b = new Rect(random.nextInt(41) - 10, random.nextInt(41) - 10, random.nextInt(21), random.nextInt(21));

            assertEquals(pixels(a, b), a.intersect(b).area(), a + " and " + b);
            assertEquals(a.intersect(b), b.intersect(a), "the intersection is symmetric");
        }
    }

    @Test
    void givenTouchingNestedAndEqualRectangles_whenIntersected_thenTheyShareWhatHalfOpenSetsShare() {
        Rect a = new Rect(0, 0, 10, 10);

        assertEquals(0, a.intersect(new Rect(10, 0, 5, 5)).area(), "touching on the right");
        assertEquals(0, a.intersect(new Rect(0, 10, 5, 5)).area(), "touching below");
        assertEquals(0, a.intersect(new Rect(-5, 0, 5, 5)).area(), "touching on the left");
        assertEquals(0, a.intersect(new Rect(0, -5, 5, 5)).area(), "touching above");
        assertEquals(1, a.intersect(new Rect(9, 9, 5, 5)).area(), "one pixel in the corner");
        assertEquals(a, a.intersect(a));
        assertEquals(new Rect(2, 2, 3, 3), a.intersect(new Rect(2, 2, 3, 3)));
        assertEquals(a, a.intersect(new Rect(-100, -100, 300, 300)));
        assertEquals(Rect.EMPTY, a.intersect(new Rect(0, 0, 0, 0)), "a zero-size rectangle has no pixel");
        assertEquals(0, new Rect(3, 3, 0, 5).area());
    }

    @Test
    void givenTheEndsOfTheRanges_whenIntersected_thenTheAreaIsExactInSixtyFourBits() {
        int[] corners = {-1_000_000, 0, 1_000_000};
        Rect other = new Rect(-1_000_000, -1_000_000, 1_000_000, 1_000_000);
        for (int x : corners) {
            for (int y : corners) {
                Rect big = new Rect(x, y, 1_000_000, 1_000_000);
                long x0 = Math.max(x, -1_000_000);
                long x1 = Math.min(x + 1_000_000L, 0);
                long y0 = Math.max(y, -1_000_000);
                long y1 = Math.min(y + 1_000_000L, 0);
                BigInteger expected = x1 > x0 && y1 > y0
                        ? BigInteger.valueOf(x1 - x0).multiply(BigInteger.valueOf(y1 - y0))
                        : BigInteger.ZERO;

                assertEquals(expected, BigInteger.valueOf(big.intersect(other).area()), x + "," + y);
            }
        }
        assertEquals(BigInteger.TEN.pow(12), BigInteger.valueOf(other.intersect(other).area()), "an area of 10^12");
    }

    @Test
    void givenAPartOfAWhole_whenReportedInPermille_thenItIsRoundedDownAndLimited() {
        assertEquals(1, Rules.permille(1, 1_000_000, 1, 999), "a sliver is one, not none");
        assertEquals(999, Rules.permille(999_999, 1_000_000, 1, 999), "almost all is 999, not all");
        assertEquals(1000, Rules.permille(5, 5, 1, 1000));
        assertEquals(500, Rules.permille(1, 2, 1, 999));
        assertEquals(333, Rules.permille(1, 3, 1, 999), "rounded down");
        assertEquals(666, Rules.permille(2, 3, 1, 999), "rounded down, not to 667");
        assertEquals(208, Rules.permille(1920, 9216, 1, 999), "208.33");
        assertEquals(777, Rules.permille(7840, 10_080, 1, 999), "777.77");
        assertEquals(
                999,
                Rules.permille(1_000_000_000_000L - 1, 1_000_000_000_000L, 1, 999),
                "the largest area of the format stays inside 64 bits");
    }
}
