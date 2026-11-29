package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.mushcode.MushErrors;
import org.junit.jupiter.api.Test;

class BuiltinSupportTest {

  @Test
  void padBuildsLeadAndTrail() {
    assertEquals("--ab-", BuiltinSupport.pad("ab", '-', 2, 1).asString());
    assertEquals("ab", BuiltinSupport.pad("ab", '-', 0, 0).asString());
  }

  @Test
  void padRejectsOutputPastLbufWithoutAllocating() {
    assertEquals("x".repeat(7999), BuiltinSupport.pad("", 'x', 7999, 0).asString());
    assertEquals(MushErrors.STRING_TOO_LONG, BuiltinSupport.pad("a", 'x', 7999, 0).asString());
    // would be a ~9.2e18-char allocation if the cap weren't checked first
    assertEquals(
        MushErrors.STRING_TOO_LONG,
        BuiltinSupport.pad("", 'x', Long.MAX_VALUE / 2, Long.MAX_VALUE / 2).asString());
  }

  @Test
  void splitListPicksRuleBySeparator() {
    assertArrayEquals(new String[] {"a", "b"}, BuiltinSupport.splitList("  a   b ", ' '));
    assertArrayEquals(new String[] {"a", "", "b"}, BuiltinSupport.splitList("a--b", '-'));
    assertArrayEquals(new String[0], BuiltinSupport.splitList("", '-'));
  }
}
