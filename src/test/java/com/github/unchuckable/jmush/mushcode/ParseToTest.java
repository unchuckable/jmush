package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@link ParseTo}: {@code parse_to} as commands split and clean up their arguments. */
class ParseToTest {

  @Test
  void splitsAtTheDelimiterAndResumesAfterIt() {
    ParseTo cursor = new ParseTo("a=b=c", true);
    assertEquals("a", cursor.next('=', 0));
    assertFalse(cursor.done());
    assertEquals("b=c", cursor.rest());
    assertEquals("b", cursor.next('=', 0));
    assertEquals("c", cursor.next('=', 0));
    assertTrue(cursor.done());
    assertNull(cursor.rest());
    assertNull(cursor.next('=', 0));
  }

  @Test
  void anEmptyRestIsOneEmptyPiece() {
    ParseTo cursor = new ParseTo("a=", true);
    assertEquals("a", cursor.next('=', 0));
    assertEquals("", cursor.next('=', 0));
    assertTrue(cursor.done());
  }

  @Test
  void delimitersInsideNestingDontCount() {
    assertEquals("f(a=b)", new ParseTo("f(a=b)=c", true).next('=', 0));
    assertEquals("[a=b]", new ParseTo("[a=b]=c", true).next('=', 0));
    assertEquals("{a=b}", new ParseTo("{a=b}=c", true).next('=', 0));
    assertEquals("a\\=b", new ParseTo("a\\=b=c", true).next('=', 0));
    assertEquals("a%=b", new ParseTo("a%=b=c", true).next('=', 0));
  }

  @Test
  void anUnmatchedCloserIsTheDelimiter() {
    // a closer unwinds only to a matching opener; otherwise it ends the piece if it's the delimiter
    ParseTo cursor = new ParseTo("x)y", true);
    assertEquals("x", cursor.next(')', 0));
    assertEquals("y", cursor.rest());
    // the ')' doesn't close the '[', so it is the delimiter, as in cat([a)b])
    assertEquals("[a", new ParseTo("[a)b]", true).next(')', 0));
    assertEquals("[a)b]", new ParseTo("[a)b]", true).next('=', 0));
  }

  @Test
  void stripRemovesBracesAndStripEscRemovesBackslashes() {
    assertEquals("a=b", new ParseTo("{a=b}=c", true).next('=', ParseTo.STRIP));
    assertEquals("x {y} z", new ParseTo("x {{y}} z", true).next('\0', ParseTo.STRIP));
    assertEquals("a=b", new ParseTo("a\\=b=c", true).next('=', ParseTo.STRIP_ESC));
    // percent substitutions keep their percent either way
    assertEquals("%r", new ParseTo("%r", true).next('\0', ParseTo.STRIP_ESC));
  }

  @Test
  void spaceCompressionDropsLeadingAndTrailingSpacesAndSquashesRuns() {
    assertEquals("a b", new ParseTo("  a    b  =c", true).next('=', 0));
    assertEquals("a    b", new ParseTo("a    b", true).next('\0', ParseTo.NO_COMPRESS));
    // inside braces nothing is compressed
    assertEquals("{a    b}", new ParseTo("{a    b}", true).next('\0', 0));
  }

  @Test
  void withoutSpaceCompressionOnlyTheStripFlagsTrim() {
    assertEquals("  a    b ", new ParseTo("  a    b =c", false).next('=', 0));
    assertEquals("a    b ", new ParseTo("  a    b =c", false).next('=', ParseTo.STRIP_LS));
    assertEquals("  a    b", new ParseTo("  a    b =c", false).next('=', ParseTo.STRIP_TS));
  }

  @Test
  void stripAroundRemovesOneEnclosingGroup() {
    assertEquals("x y", new ParseTo("{ x y }", true).next('\0', ParseTo.STRIP_AROUND));
    assertEquals("{a} {b}", new ParseTo("{a} {b}", true).next('\0', 0));
    assertEquals("", new ParseTo("{ }", true).next('\0', ParseTo.STRIP_AROUND));
  }
}
