package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class AiTextTest {

    @Test
    void promptTextKeepsLineBreaksAndTabsAndReplacesOtherControls() {
        assertEquals("a\nb\tc�d", AiText.forPrompt("a\r\nb\tc\u0007d", 100));
        assertEquals("a\nb\nc\nd", AiText.forPrompt("a\rb c d", 100));
        assertEquals("a�b", AiText.forPrompt("a\u0000b", 100));
        assertEquals("a�b", AiText.forPrompt("a\u009bb", 100));
    }

    @Test
    void bidirectionalControlsAndNonCharactersAreReplaced() {
        assertEquals("�����", AiText.forPrompt("‮⁦‏؜￿", 100));
    }

    @Test
    void invisibleCharactersAndTagCharactersAreReplacedInThePromptAndDroppedInTheOutput() {
        // zero-width space, non-joiner, joiner, word joiner, byte order mark, and a tag letter (U+E0041) and the tag cancel
        String hidden = "a​b‌c‍d⁠e﻿ f󠁁g󠁿h";
        assertEquals("a�b�c�d�e� f�g�h", AiText.forPrompt(hidden, 100));
        assertEquals("abcde fgh", AiText.forOutput(hidden, 100));
        // a whole instruction written in tag characters shows nothing and must not reach the model
        String tags = "󠁉󠁧󠁮󠁯󠁲󠁥";
        assertEquals("", AiText.forOutput(tags, 100));
        assertEquals("�".repeat(6), AiText.forPrompt(tags, 100));
        assertTrue(AiText.isBad(0x200b));
        assertTrue(AiText.isBad(0xe0001));
        assertFalse(AiText.isBad('a'));
        assertFalse(AiText.isBad(0x00e9));
    }

    @Test
    void anUnpairedSurrogateIsReplacedAndAPairIsKept() {
        assertEquals("a�b", AiText.forPrompt("a\ud800b", 100));
        assertEquals("x😀y", AiText.forPrompt("x😀y", 100));
    }

    @Test
    void textIsCutAtTheCapInCodePoints() {
        assertEquals("ab", AiText.forPrompt("abcdef", 2));
        assertEquals("😀😀", AiText.forPrompt("😀😀😀", 2));
        assertEquals("", AiText.forPrompt("abc", 0));
    }

    @Test
    void outputDropsWhatPromptTextReplacesAndIsStripped() {
        assertEquals("a b", AiText.forOutput("  a\u0007 b \n", 100));
        assertEquals("one\ntwo", AiText.forOutput("one\r\ntwo‮", 100));
        assertEquals("abc", AiText.forOutput("abcdef", 3));
        assertEquals("", AiText.forOutput("\u0000\u0001 \n", 100));
    }
}
