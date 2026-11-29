package com.avpuser.textextraction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Word "Insert → Symbol" characters written as U+F000 + Symbol code are restored exactly. */
class SymbolFontCharactersTest {

    @Test
    void restoresLabSymbolsFromSymbolEncoding() {
        assertEquals("≤", SymbolFontCharacters.toUnicode(0xF0A3));
        assertEquals("≥", SymbolFontCharacters.toUnicode(0xF0B3));
        assertEquals("±", SymbolFontCharacters.toUnicode(0xF0B1));
        assertEquals("↑", SymbolFontCharacters.toUnicode(0xF0AD));
        assertEquals("↓", SymbolFontCharacters.toUnicode(0xF0AF));
        assertEquals("×", SymbolFontCharacters.toUnicode(0xF0B4));
        assertEquals("°", SymbolFontCharacters.toUnicode(0xF0B0));
        String mu = SymbolFontCharacters.toUnicode(0xF06D);
        assertTrue("μ".equals(mu) || "µ".equals(mu), mu);
    }

    @Test
    void unknownOrOutOfRangeCodesAreNotGuessed() {
        assertNull(SymbolFontCharacters.toUnicode(0xF000));
        assertNull(SymbolFontCharacters.toUnicode(0xF07F));
        assertNull(SymbolFontCharacters.toUnicode(0xE000));
        assertNull(SymbolFontCharacters.toUnicode('≤'));
    }

    @Test
    void privateUseRange() {
        assertTrue(SymbolFontCharacters.isPrivateUse(0xF06D));
        assertTrue(SymbolFontCharacters.isPrivateUse(0xE000));
        assertFalse(SymbolFontCharacters.isPrivateUse('µ'));
        assertFalse(SymbolFontCharacters.isPrivateUse(0xFFFD));
    }
}
