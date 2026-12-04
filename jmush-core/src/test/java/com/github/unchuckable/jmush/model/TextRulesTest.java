package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

/** Compatible-mode rules the oracle corpus can't reach (see {@code text-input-filter.json}). */
class TextRulesTest {

  private static final TextRules TEXT = TextRules.COMPATIBLE;
  private static final char BACKSPACE = (char) 8;
  private static final char DEL = (char) 127;

  @Test
  void inputKeepsOnlyPrintableAscii() {
    String plain = "think add(1,2)";
    assertSame(plain, TEXT.filterInput(plain));
    assertEquals("ucstr( abc)", TEXT.filterInput("ucstr(àé abc)"));
    assertEquals("ab", TEXT.filterInput("a" + (char) 9 + "b"));
    assertEquals("ab", TEXT.filterInput("a" + (char) 28 + "b" + (char) 200));
  }

  @Test
  void backspaceAndDelDeleteThePreviousCharacter() {
    assertEquals("b", TEXT.filterInput("a" + BACKSPACE + "b"));
    assertEquals("ac", TEXT.filterInput("ab" + DEL + "c"));
    assertEquals("c", TEXT.filterInput("ab" + BACKSPACE + BACKSPACE + BACKSPACE + "c"));
  }

  @Test
  void inputIsCappedAtTheLineBuffer() {
    String longLine = "x".repeat(TextRules.MAX_INPUT_LINE + 10);
    assertEquals(TextRules.MAX_INPUT_LINE, TEXT.filterInput(longLine).length());
    assertEquals(TextRules.MAX_INPUT_LINE, TEXT.filterInput("é" + longLine).length());
  }

  @Test
  void caseRulesAreAsciiOnly() {
    assertEquals("ÀÉ ABC SS ß", TEXT.toUpper("ÀÉ abc ss ß"));
    assertEquals("àé abc", TEXT.toLower("àé ABC"));
    assertEquals("éa", TEXT.capitalize("éa"));
    assertEquals("Ab", TEXT.capitalize("ab"));
    assertEquals('É', TEXT.fold('É')); // no case outside ASCII
    assertEquals('a', TEXT.fold('A'));
  }
}
