package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.TimeZone;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The arithmetic of docs/ui-contrast.md section 3 and the model of 4.5: the table {@code LIN} against its pinned hash, the
 * listed values and an independent computation with {@code BigDecimal}; luminance and ratio against the hand-worked
 * numbers; compositing; the nine integers of each mode against the paper; the clamp and the nearest swatch.
 */
@Tag("unit")
class ColorsTest {

    private static final MathContext PRECISE = new MathContext(60);

    // ---- LIN ---------------------------------------------------------------------------------------------

    @Test
    void theTableIsThePinnedOneAndHasTheListedValues() {
        assertEquals(3605, Colors.listing().length());
        assertEquals("10930e8533b73e150e35b956cc0909d66ef30b3b41a95a7abd67b80b830b99b2", Colors.listingSha256());
        assertEquals(Colors.LIN_SHA256, Colors.listingSha256());
        long[][] listed = {
            {0, 0}, {32, 144438436L}, {64, 512694584L}, {118, 1811642442L}, {119, 1844749945L}, {148, 2961382708L},
            {149, 3005437944L}, {210, 6444796820L}, {224, 7454042095L}, {255, 10000000000L}
        };
        for (long[] entry : listed) {
            assertEquals(entry[1], Colors.LIN[(int) entry[0]], "LIN[" + entry[0] + "]");
        }
    }

    @Test
    void everyEntryEqualsAnIndependentComputationWith60DigitDecimals() {
        for (int c = 0; c < 256; c++) {
            BigDecimal x = new BigDecimal(c).divide(new BigDecimal(255), PRECISE);
            BigDecimal lin = x.compareTo(new BigDecimal("0.04045")) <= 0
                    ? x.divide(new BigDecimal("12.92"), PRECISE)
                    : power24((x.add(new BigDecimal("0.055"))).divide(new BigDecimal("1.055"), PRECISE));
            long expected = lin.multiply(BigDecimal.TEN.pow(10)).add(new BigDecimal("0.5")).setScale(0, RoundingMode.FLOOR).longValueExact();
            assertEquals(expected, Colors.LIN[c], "LIN[" + c + "]");
        }
    }

    /** {@code y ^ 2.4 = (y ^ 12) ^ (1/5)}: an exact power and a Newton root, so that nothing comes from {@code pow}. */
    private static BigDecimal power24(BigDecimal y) {
        BigDecimal a = y.pow(12, PRECISE);
        BigDecimal root = BigDecimal.ONE;
        for (int i = 0; i < 200; i++) {
            BigDecimal next = root.multiply(new BigDecimal(4))
                    .add(a.divide(root.pow(4), PRECISE))
                    .divide(new BigDecimal(5), PRECISE);
            if (next.subtract(root).abs().compareTo(new BigDecimal("1e-50")) < 0) {
                return next;
            }
            root = next;
        }
        return root;
    }

    @Test
    void theThresholdOfWcag20And22GiveTheSameTableForEightBitChannels() {
        // 10/255 is under both 0.03928 and 0.04045, 11/255 is over both: no channel lies between them
        assertTrue(10 / 255.0 < 0.03928 && 11 / 255.0 > 0.04045);
    }

    // ---- luminance and ratio ----------------------------------------------------------------------------------

    @Test
    void theRatiosOfThePairsOfTheDocumentAreFloored() {
        assertEquals(2100, Colors.ratio(0xFFFFFF, 0x000000));
        assertEquals(2100, Colors.ratio(0x000000, 0xFFFFFF));
        assertEquals(100, Colors.ratio(0x123456, 0x123456));
        assertEquals(447, Colors.ratio(0x777777, 0xFFFFFF));
        assertEquals(454, Colors.ratio(0x767676, 0xFFFFFF));
        assertEquals(303, Colors.ratio(0x949494, 0xFFFFFF));
        assertEquals(299, Colors.ratio(0x959595, 0xFFFFFF));
        assertEquals(399, Colors.ratio(0xFF0000, 0xFFFFFF), "3.9985 is 399, not 400");
        assertEquals(525, Colors.ratio(0xFF0000, 0x000000));
        assertEquals(1629, Colors.ratio(0xFFFFFF, 0x202020));
        assertEquals(1234, Colors.ratio(0xE0E0E0, 0x202020));
    }

    @Test
    void theLuminanceOfWhiteIsOneInItsUnitsAndTheWeightsSumToTenThousand() {
        assertEquals(100_000_000_000_000L, Colors.luminance(0xFFFFFF));
        assertEquals(0, Colors.luminance(0x000000));
        assertEquals(10_000, 2126 + 7152 + 722);
        assertEquals(21_260_000_000_000L, Colors.luminance(0xFF0000));
        assertEquals(10000L * Colors.LIN[32], Colors.luminance(0x202020));
    }

    @Test
    void aRatioIsComparedToItsRequirementWithoutAFloat_exactlyAtEqualityAndOneUnitUnder() {
        // L2 = 0 gives D = 5 * 10^12; a ratio of exactly 4.5 needs N = 22.5 * 10^12, so L1 = 17.5 * 10^12
        long atEquality = Colors.ratio(17_500_000_000_000L, 0);
        long oneUnderInN = Colors.ratio(17_500_000_000_000L - 1, 0);

        assertEquals(450, atEquality);
        assertEquals(449, oneUnderInN, "4.4999999... does not reach 4.5");
        assertTrue(100L * (17_500_000_000_000L + 5_000_000_000_000L) >= 450L * 5_000_000_000_000L);
        assertTrue(100L * (17_500_000_000_000L - 1 + 5_000_000_000_000L) < 450L * 5_000_000_000_000L);
    }

    @Test
    void everyPairOfTheFiveChannelValuesAgreesWithABruteForceDecimalComputation() {
        int[] values = {0, 32, 64, 119, 255};
        for (int a : values) {
            for (int b : values) {
                int rgbA = a << 16 | b << 8 | a;
                int rgbB = b << 16 | a << 8 | b;
                assertEquals(reference(rgbA, rgbB), Colors.ratio(rgbA, rgbB), Integer.toHexString(rgbA) + "/" + Integer.toHexString(rgbB));
            }
        }
    }

    /** {@code floor(100 * (L1 + 0.05) / (L2 + 0.05))} with decimals, from the table's values as decimals. */
    private static long reference(int rgbA, int rgbB) {
        BigDecimal a = luminance(rgbA);
        BigDecimal b = luminance(rgbB);
        BigDecimal hi = a.max(b).add(new BigDecimal("0.05"));
        BigDecimal lo = a.min(b).add(new BigDecimal("0.05"));
        return hi.multiply(new BigDecimal(100)).divide(lo, 40, RoundingMode.DOWN).setScale(0, RoundingMode.FLOOR).longValueExact();
    }

    private static BigDecimal luminance(int rgb) {
        BigDecimal unit = new BigDecimal(BigInteger.TEN.pow(10));
        return new BigDecimal("0.2126").multiply(new BigDecimal(Colors.LIN[(rgb >> 16) & 255]).divide(unit))
                .add(new BigDecimal("0.7152").multiply(new BigDecimal(Colors.LIN[(rgb >> 8) & 255]).divide(unit)))
                .add(new BigDecimal("0.0722").multiply(new BigDecimal(Colors.LIN[rgb & 255]).divide(unit)));
    }

    // ---- compositing -------------------------------------------------------------------------------------

    @Test
    void aTranslucentForegroundIsCompositedInEncodedValuesAndRoundedToNearest() {
        assertEquals(0xD2D2D2, Colors.composite(0xFFFFFF, 204, 0x202020), "8.3: ammo_text");
        assertEquals(0x202020, Colors.composite(0xFFFFFF, 0, 0x202020));
        assertEquals(0xFFFFFF, Colors.composite(0xFFFFFF, 255, 0x202020));
        for (int alpha : new int[] {0, 1, 127, 128, 204, 254, 255}) {
            for (int f : new int[] {0, 1, 100, 255}) {
                for (int b : new int[] {0, 77, 255}) {
                    int expected = Math.round((alpha * f + (255 - alpha) * b) / 255.0f);
                    int rgb = Colors.composite(f << 16, alpha, b << 16);
                    assertEquals(expected, rgb >> 16, "alpha " + alpha + " f " + f + " b " + b);
                }
            }
        }
    }

    // ---- the colour-vision model ----------------------------------------------------------------------------------

    @Test
    void theNineIntegersOfEachModeAreThePrintedNumbersTimesAMillion() {
        int[][][] paper = {
            {{152286, 1052583, -204868}, {114503, 786281, 99216}, {-3882, -48116, 1051998}},
            {{367322, 860646, -227968}, {280085, 672501, 47413}, {-11820, 42940, 968881}},
            {{1255528, -76749, -178779}, {-78411, 930809, 147602}, {4733, 691367, 303900}}
        };
        VisionMode[] modes = VisionMode.values();
        assertEquals(3, modes.length);
        assertEquals("protanopia", modes[0].wire());
        assertEquals("deuteranopia", modes[1].wire());
        assertEquals("tritanopia", modes[2].wire());
        for (int m = 0; m < 3; m++) {
            for (int row = 0; row < 3; row++) {
                int sum = 0;
                for (int column = 0; column < 3; column++) {
                    assertEquals(paper[m][row][column], modes[m].entry(row, column), modes[m] + " " + row + "," + column);
                    sum += modes[m].entry(row, column);
                }
                assertTrue(Math.abs(sum - 1_000_000) <= 1, modes[m] + " row " + row + " sums to " + sum);
            }
        }
    }

    @Test
    void aChannelUnderZeroAndOverOneIsClamped() {
        // red under protanopia: the third row is -0.003882 of red, clamped to 0 (8.4)
        long[] red = VisionMode.PROTANOPIA.simulate(0xFF0000);
        assertEquals(1_522_860_000L, red[0]);
        assertEquals(1_145_030_000L, red[1]);
        assertEquals(0, red[2]);
        // white under deuteranopia: the rows sum to 1.000000, 0.999999 and 1.000001 (clamped to one)
        long[] white = VisionMode.DEUTERANOPIA.simulate(0xFFFFFF);
        assertEquals(Colors.ONE, white[0]);
        assertEquals(9_999_990_000L, white[1]);
        assertEquals(Colors.ONE, white[2]);
    }

    @Test
    void greysKeepTheirRatioWithinOneHundredthUnderEveryMode() {
        int[] greys = {0x000000, 0x202020, 0x404040, 0x808080, 0xE0E0E0, 0xFFFFFF};
        for (VisionMode mode : VisionMode.values()) {
            for (int a : greys) {
                for (int b : greys) {
                    long normal = Colors.ratio(a, b);
                    long simulated = Colors.ratio(Colors.luminance(mode.simulate(a)), Colors.luminance(mode.simulate(b)));
                    assertTrue(Math.abs(normal - simulated) <= 1, mode + " " + Integer.toHexString(a) + "/" + Integer.toHexString(b));
                }
            }
        }
    }

    @Test
    void theSimulatedRatiosOfTheRedPairsAreTheHandWorkedOnes() {
        long redOnBlack = Colors.ratio(Colors.luminance(VisionMode.PROTANOPIA.simulate(0xFF0000)), 0);
        assertEquals(328, redOnBlack);
        assertEquals(
                181,
                Colors.ratio(
                        Colors.luminance(VisionMode.PROTANOPIA.simulate(0xFF0000)),
                        Colors.luminance(VisionMode.PROTANOPIA.simulate(0x004000))));
        assertEquals(
                390,
                Colors.ratio(
                        Colors.luminance(VisionMode.DEUTERANOPIA.simulate(0xFF0000)),
                        Colors.luminance(VisionMode.DEUTERANOPIA.simulate(0x004000))));
        assertEquals(
                303,
                Colors.ratio(
                        Colors.luminance(VisionMode.TRITANOPIA.simulate(0xFF0000)),
                        Colors.luminance(VisionMode.TRITANOPIA.simulate(0x004000))));
    }

    @Test
    void theSwatchIsTheNearestTableEntryAndATieGoesToTheSmallerIndex() {
        assertEquals("#6d5f00", Colors.hex(Colors.toRgb(VisionMode.PROTANOPIA.simulate(0xFF0000))));
        assertEquals("#a39000", Colors.hex(Colors.toRgb(VisionMode.DEUTERANOPIA.simulate(0xFF0000))));
        assertEquals("#ff000f", Colors.hex(Colors.toRgb(VisionMode.TRITANOPIA.simulate(0xFF0000))));
        assertEquals(0, Colors.nearest(0));
        assertEquals(255, Colors.nearest(Colors.ONE));
        assertEquals(255, Colors.nearest(Colors.ONE + 5));
        assertEquals(10, Colors.nearest(Colors.LIN[10]));
        long between = Colors.LIN[10] + (Colors.LIN[11] - Colors.LIN[10]) / 2;
        long middle = (Colors.LIN[10] + Colors.LIN[11]) / 2;
        assertEquals(Colors.LIN[11] - middle >= middle - Colors.LIN[10] ? 10 : 11, Colors.nearest(middle));
        assertTrue(Colors.nearest(between) == 10 || Colors.nearest(between) == 11);
        // an exact tie (an even gap) goes to the smaller index
        for (int c = 1; c < 256; c++) {
            long gap = Colors.LIN[c] - Colors.LIN[c - 1];
            if (gap % 2 == 0) {
                assertEquals(c - 1, Colors.nearest(Colors.LIN[c - 1] + gap / 2), "tie between " + (c - 1) + " and " + c);
                break;
            }
        }
    }

    @Test
    void aColourIsWrittenInLowerCaseWithSixDigitsInAnyLocale() {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try {
            for (String tag : new String[] {"tr-TR", "ar-EG", "de-DE"}) {
                Locale.setDefault(Locale.forLanguageTag(tag));
                assertEquals("#00ff0a", Colors.hex(0x00FF0A));
                assertEquals("#000000", Colors.hex(0));
                assertEquals("#abcdef", Colors.hex(0xABCDEF));
                assertEquals(Colors.LIN_SHA256, Colors.listingSha256());
            }
        } finally {
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
        }
    }

    @Test
    void theCollapseRuleHasItsMarginOfOneHundredthAndItsSeveritiesTheirEdges() {
        long required = 450;
        assertTrue(Rules.collapses(true, required - 2, required), "R - 2 collapses");
        assertTrue(!Rules.collapses(true, required - 1, required), "R - 1 does not");
        assertTrue(!Rules.collapses(true, required, required));
        assertTrue(!Rules.collapses(false, 100, required), "a pair that failed is not evaluated");
        assertEquals(io.shipcheck.backend.module.Severity.HIGH, Rules.collapseSeverity(199));
        assertEquals(io.shipcheck.backend.module.Severity.MEDIUM, Rules.collapseSeverity(200));
        assertEquals(io.shipcheck.backend.module.Severity.HIGH, Rules.textSeverity(299));
        assertEquals(io.shipcheck.backend.module.Severity.MEDIUM, Rules.textSeverity(300));
    }
}
