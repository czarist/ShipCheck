package io.shipcheck.backend.modules.ui_contrast;

import java.util.Locale;

/**
 * The three colour-vision modes of docs/ui-contrast.md 4.5: Machado, Oliveira and Fernandes (2009), Table 1, severity 1.0,
 * applied to linear RGB. Each matrix is the nine printed numbers times 10^6, as integers (row by row); the order of the
 * constants is the order of the findings and of the result document (protanopia, deuteranopia, tritanopia).
 */
enum VisionMode {
    PROTANOPIA(new int[][] {{152286, 1052583, -204868}, {114503, 786281, 99216}, {-3882, -48116, 1051998}}),
    DEUTERANOPIA(new int[][] {{367322, 860646, -227968}, {280085, 672501, 47413}, {-11820, 42940, 968881}}),
    TRITANOPIA(new int[][] {{1255528, -76749, -178779}, {-78411, 930809, 147602}, {4733, 691367, 303900}});

    private final int[][] matrix;

    VisionMode(int[][] matrix) {
        this.matrix = matrix;
    }

    /** The value on the wire ({@code visionMode}, and the keys of {@code simulated} and {@code collapsing}). */
    String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** One entry of the matrix, in millionths. */
    int entry(int row, int column) {
        return matrix[row][column];
    }

    /**
     * The colour as this mode shows it: the linear channels (10^-10 units) of {@code rgb} through the matrix, each result
     * rounded half up in 10^-10 units and clamped to 0 to 10^10.
     */
    long[] simulate(int rgb) {
        long v0 = Colors.LIN[(rgb >> 16) & 0xFF];
        long v1 = Colors.LIN[(rgb >> 8) & 0xFF];
        long v2 = Colors.LIN[rgb & 0xFF];
        long[] s = new long[3];
        for (int i = 0; i < 3; i++) {
            long sum = matrix[i][0] * v0 + matrix[i][1] * v1 + matrix[i][2] * v2;
            s[i] = Math.max(0, Math.min(Colors.ONE, Math.floorDiv(sum + 500_000L, 1_000_000L)));
        }
        return s;
    }
}
