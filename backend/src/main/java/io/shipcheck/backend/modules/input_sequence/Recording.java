package io.shipcheck.backend.modules.input_sequence;

import java.util.Arrays;
import java.util.List;

/**
 * A recording that was read and is valid (docs/input-sequence.md, 3): the labels, the devices with their controls,
 * and the rows of {@code events} (what the device reported) and {@code applied} (what the game used) as primitive
 * arrays, in array order, with the value in millionths (D5: integers only). It is never built from a recording that has
 * a problem.
 *
 * @param name the label {@code recording.name}, or null
 * @param profile the label {@code recording.profile}, or null
 */
record Recording(String name, String profile, List<Device> devices, Rows events, Rows applied) {

    enum DeviceKind {
        GAMEPAD,
        KEYBOARD,
        MOUSE;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        static DeviceKind fromWire(String text) {
            for (DeviceKind kind : values()) {
                if (kind.wire().equals(text)) {
                    return kind;
                }
            }
            return null;
        }
    }

    enum ControlType {
        AXIS,
        TRIGGER,
        BUTTON;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        static ControlType fromWire(String text) {
            for (ControlType type : values()) {
                if (type.wire().equals(text)) {
                    return type;
                }
            }
            return null;
        }
    }

    /** A control: its name, its type and the label of its stick (null when it has none). */
    record Control(String name, ControlType type, String stick) {}

    record Device(String id, DeviceKind kind, List<Control> controls) {}

    /** The rows of one array: parallel primitive arrays, {@code size} of them in use. */
    static final class Rows {

        private static final int FIRST = 256;

        long[] time = new long[FIRST];
        byte[] device = new byte[FIRST];
        byte[] control = new byte[FIRST];
        int[] value = new int[FIRST];
        int size;

        void add(long t, int d, int c, int v) {
            if (size == time.length) {
                int grown = (int) Math.min((long) size * 2, Integer.MAX_VALUE - 8);
                time = Arrays.copyOf(time, grown);
                device = Arrays.copyOf(device, grown);
                control = Arrays.copyOf(control, grown);
                value = Arrays.copyOf(value, grown);
            }
            time[size] = t;
            device[size] = (byte) d;
            control[size] = (byte) c;
            value[size] = v;
            size++;
        }
    }
}
