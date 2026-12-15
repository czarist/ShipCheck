package io.shipcheck.backend.ingest;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * How the bytes of a zip entry name become text (docs/api.md, "Zip"): UTF-8 when the entry says so (general-purpose
 * flag bit 11) or when the bytes are valid UTF-8, otherwise code page 437, the default of the zip specification.
 * Code page 437 gives a character to every byte, so the one name that cannot be decoded is an entry flagged as
 * UTF-8 whose bytes are not: its text carries U+FFFD and it is skipped as {@code invalid_name}. A name charset
 * never makes an archive unreadable. The table is here, not taken from the JDK, because a jlink'd runtime may not
 * include the module that has the charset.
 */
final class ZipNames {

    /** The decoded name and whether some of its bytes could not be decoded. */
    record Decoded(String text, boolean undecodable) {}

    /** Code page 437 for the bytes 0x80 to 0xFF; the bytes below stay what they are (the controls included). */
    private static final String CP437_HIGH =
            "ÇüéâäàåçêëèïîìÄÅ"
                    + "ÉæÆôöòûùÿÖÜ¢£¥₧ƒ"
                    + "áíóúñÑªº¿⌐¬½¼¡«»"
                    + "░▒▓│┤╡╢╖╕╣║╗╝╜╛┐"
                    + "└┴┬├─┼╞╟╚╔╩╦╠═╬╧"
                    + "╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀"
                    + "αßΓπΣσµτΦΘΩδ∞φε∩"
                    + "≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ ";

    private final CharsetDecoder utf8 = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

    Decoded decode(byte[] raw, boolean utf8Flag) {
        try {
            utf8.reset();
            return new Decoded(utf8.decode(ByteBuffer.wrap(raw)).toString(), false);
        } catch (CharacterCodingException e) {
            if (utf8Flag) {
                return new Decoded(new String(raw, StandardCharsets.UTF_8), true);
            }
            return new Decoded(cp437(raw), false);
        }
    }

    static String cp437(byte[] raw) {
        StringBuilder text = new StringBuilder(raw.length);
        for (byte b : raw) {
            int value = b & 0xFF;
            text.append(value < 0x80 ? (char) value : CP437_HIGH.charAt(value - 0x80));
        }
        return text.toString();
    }
}
