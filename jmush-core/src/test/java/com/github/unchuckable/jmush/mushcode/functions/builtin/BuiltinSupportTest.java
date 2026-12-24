package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;
import org.junit.jupiter.api.Test;

class BuiltinSupportTest {

  @Test
  void padBuildsLeadAndTrail() {
    assertEquals("--ab-", BuiltinSupport.pad("ab", '-', 2, 1).asString());
    assertEquals("ab", BuiltinSupport.pad("ab", '-', 0, 0).asString());
  }

  @Test
  void padTruncatesToLbufWithoutAllocatingPastIt() {
    assertEquals("x".repeat(7999), BuiltinSupport.pad("", 'x', 7999, 0).asString());
    assertEquals("x".repeat(7999), BuiltinSupport.pad("a", 'x', 7999, 0).asString());
    assertEquals("a" + "x".repeat(7998), BuiltinSupport.pad("a", 'x', 0, 7999).asString());
    // would be a ~9.2e18-char allocation if each piece weren't clamped first
    assertEquals(
        7999,
        BuiltinSupport.pad("", 'x', Long.MAX_VALUE / 2, Long.MAX_VALUE / 2).asString().length());
  }

  @Test
  void appendSafeStrDropsAnOverflowingStringWhenSevenOrFewerCharsRemain() {
    StringBuilder roomFor8 = new StringBuilder(" ".repeat(7991));
    Lbuf.appendSafeStr(roomFor8, "abcdefghij");
    assertEquals(" ".repeat(7991) + "abcdefgh", roomFor8.toString());

    StringBuilder roomFor7 = new StringBuilder(" ".repeat(7992));
    Lbuf.appendSafeStr(roomFor7, "abcdefghij");
    assertEquals(7992, roomFor7.length());

    StringBuilder fits = new StringBuilder(" ".repeat(7997));
    Lbuf.appendSafeStr(fits, "ab");
    assertEquals(7999, fits.length());
  }

  @Test
  void splitListPicksRuleBySeparator() {
    assertEquals(List.of("a", "b"), BuiltinSupport.splitList("  a   b ", ' '));
    assertEquals(List.of("a", "", "b"), BuiltinSupport.splitList("a--b", '-'));
    assertEquals(List.of(), BuiltinSupport.splitList("", '-'));
    assertEquals(List.of(), BuiltinSupport.splitList("   ", ' '));
    assertEquals(List.of(""), BuiltinSupport.list2arr("   ", ' '));
  }

  @Test
  void trimSpaceSepStripsOnlySpaces() {
    assertEquals("a", BuiltinSupport.trimSpaceSep("  a  ", ' '));
    assertEquals("\ta\t", BuiltinSupport.trimSpaceSep(" \ta\t ", ' '));
    assertEquals("", BuiltinSupport.trimSpaceSep("   ", ' '));
    assertEquals(" a ", BuiltinSupport.trimSpaceSep(" a ", '-'));
  }

  @Test
  void splitTokensAlwaysYieldsAtLeastOneToken() {
    assertEquals(List.of(""), BuiltinSupport.splitTokens("", ' '));
    assertEquals(List.of("a", "b"), BuiltinSupport.splitTokens("a   b", ' '));
    assertEquals(List.of("", "a"), BuiltinSupport.splitTokens(" a", ' '));
    assertEquals(List.of("a", "", "b", ""), BuiltinSupport.splitTokens("a--b-", '-'));
  }

  @Test
  void splitValuesGivesTheSameElementsAsSplitTokens() {
    List<String> lists =
        List.of(
            "",
            " ",
            "#",
            "#1",
            "#1 #2   #3 ",
            " #1",
            "#12 foo #34",
            "#0 #00 #007 #-1 #-0 #+1",
            "#12abc #1.5 # #a ##1 12 1#2",
            "#255 #256 #16777215 #16777216 #99999999 #100000000 #2147483648 #99999999999999999999",
            "#1|#2||#3|",
            "|#1 #2|#3",
            "#1\t#2 #3\r\n",
            "#\u0661 #\u00b2");
    for (String list : lists) {
      for (char sep : new char[] {' ', '|', '#', '1'}) {
        assertEquals(
            BuiltinSupport.splitTokens(list, sep),
            BuiltinSupport.splitValues(list, sep).stream().map(Value::asString).toList(),
            "'" + list + "' split on '" + sep + "'");
      }
    }
  }

  /** Softcode can name any dbref: only object functions, returning real ones, grow the table. */
  @Test
  void splitValuesDoesNotGrowTheDbrefTable() {
    assertNotSame(
        BuiltinSupport.splitValues("#16777215", ' ').get(0),
        BuiltinSupport.splitValues("#16777215", ' ').get(0));
  }

  @Test
  void splitValuesSharesDbrefsWhateverTheSeparator() {
    for (String list : List.of("#12 foo #34", "#12|foo|#34")) {
      List<Value> values = BuiltinSupport.splitValues(list, list.charAt(3));
      assertSame(Value.ofDbRef(12), values.get(0));
      assertSame(Value.ofDbRef(34), values.get(2));
    }
  }

  @Test
  void outputSeparatorSpecialValues() {
    assertEquals("", BuiltinSupport.parseOutputSeparator(Value.of("@@")));
    assertEquals("\r\n", BuiltinSupport.parseOutputSeparator(Value.of("\r\n")));
    assertEquals(" ", BuiltinSupport.parseOutputSeparator(Value.of("")));
    assertEquals("+", BuiltinSupport.parseOutputSeparator(Value.of("+")));
  }
}
