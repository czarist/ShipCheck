package io.shipcheck.backend.modules.ui_contrast;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The arithmetic of docs/ui-contrast.md section 3, on integers in 64 bits: no {@code double} takes part in a decision. The
 * table {@code LIN} (the linear value of each 8-bit channel, in units of 10^-10) is built once with {@code StrictMath}
 * (identical on every platform) and pinned by its SHA-256 ({@link #LIN_SHA256}); a luminance is in units of 10^-14; a ratio
 * is the WCAG ratio times 100, rounded down, never up.
 */
final class Colors {

    /** One, in the units of {@link #LIN}. */
    static final long ONE = 10_000_000_000L;

    /** 0.05 in the units of a luminance (10^-14). */
    private static final long FLARE = 5_000_000_000_000L;

    /** The SHA-256 of {@link #listing()} pinned by docs/ui-contrast.md 3.1. */
    static final String LIN_SHA256 = "10930e8533b73e150e35b956cc0909d66ef30b3b41a95a7abd67b80b830b99b2";

    /** {@code LIN[c] = floor(10^10 * lin(c / 255) + 1/2)} (3.1). */
    static final long[] LIN = table();

    private Colors() {}

    private static long[] table() {
        long[] table = new long[256];
        for (int c = 0; c < 256; c++) {
            double x = c / 255.0;
            double lin = x <= 0.04045 ? x / 12.92 : StrictMath.pow((x + 0.055) / 1.055, 2.4);
            table[c] = (long) StrictMath.floor(1e10 * lin + 0.5);
        }
        return table;
    }

    /** The 256 lines {@code c,LIN[c]}, each ended by one LF: the text whose SHA-256 is pinned. */
    static String listing() {
        StringBuilder out = new StringBuilder();
        for (int c = 0; c < 256; c++) {
            out.append(c).append(',').append(LIN[c]).append('\n');
        }
        return out.toString();
    }

    /** The SHA-256 of {@link #listing()} in lower-case hexadecimal. */
    static String listingSha256() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(listing().getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
    }

    /** The relative luminance of {@code 0xRRGGBB} in units of 10^-14 (3.1): white is 10^14, black is 0. */
    static long luminance(int rgb) {
        return 2126L * LIN[(rgb >> 16) & 0xFF] + 7152L * LIN[(rgb >> 8) & 0xFF] + 722L * LIN[rgb & 0xFF];
    }

    /** The luminance of linear channels in units of 10^-10, as {@link VisionMode#simulate(int)} gives them. */
    static long luminance(long[] linear) {
        return 2126L * linear[0] + 7152L * linear[1] + 722L * linear[2];
    }

    /** The WCAG contrast ratio of two luminances times 100, rounded down (3.2): 100 for equal ones, 2100 at most. */
    static long ratio(long luminanceA, long luminanceB) {
        long numerator = Math.max(luminanceA, luminanceB) + FLARE;
        long denominator = Math.min(luminanceA, luminanceB) + FLARE;
        return Math.floorDiv(100L * numerator, denominator);
    }

    /** The ratio of two colours as they are. */
    static long ratio(int rgbA, int rgbB) {
        return ratio(luminance(rgbA), luminance(rgbB));
    }

    /** {@code floor((a * f + (255 - a) * b + 127) / 255)} per channel (4.2): {@code fg} with alpha over the opaque {@code bg}. */
    static int composite(int fg, int alpha, int bg) {
        int out = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int f = (fg >> shift) & 0xFF;
            int b = (bg >> shift) & 0xFF;
            out |= ((alpha * f + (255 - alpha) * b + 127) / 255) << shift;
        }
        return out;
    }

    /** The 8-bit value whose table entry is nearest to {@code linear}; a tie goes to the smaller index (4.5, swatches only). */
    static int nearest(long linear) {
        int low = 0;
        int high = 255;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (LIN[middle] < linear) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        if (low > 0 && linear - LIN[low - 1] <= LIN[low] - linear) {
            return low - 1;
        }
        return low;
    }

    /** The colour of simulated linear channels as {@code 0xRRGGBB}. */
    static int toRgb(long[] linear) {
        return nearest(linear[0]) << 16 | nearest(linear[1]) << 8 | nearest(linear[2]);
    }

    /** {@code #rrggbb}, lower case. */
    static String hex(int rgb) {
        return "#" + HexFormat.of().formatHex(new byte[] {(byte) (rgb >> 16), (byte) (rgb >> 8), (byte) rgb});
    }
}
