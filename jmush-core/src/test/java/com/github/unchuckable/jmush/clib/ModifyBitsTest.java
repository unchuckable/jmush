package com.github.unchuckable.jmush.clib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModifyBitsTest {

  private static int bit(String name) {
    return CLocale.minmatch(name, "alpha", 2) ? 1 : CLocale.minmatch(name, "beta", 1) ? 2 : 0;
  }

  @Test
  void setsAndClearsBitsWithCsStatus() {
    List<String> told = new ArrayList<>();
    assertEquals(
        new ModifyBits.Result(3, ModifyBits.SUCCESS),
        ModifyBits.bits(0, " al\tb ", ModifyBitsTest::bit, told::add));
    assertEquals(
        new ModifyBits.Result(2, ModifyBits.PARTIAL),
        ModifyBits.bits(3, "!ALPHA gamma", ModifyBitsTest::bit, told::add));
    assertEquals(
        new ModifyBits.Result(3, ModifyBits.FAILURE),
        ModifyBits.bits(3, "a", ModifyBitsTest::bit, told::add));
    assertEquals(
        new ModifyBits.Result(3, ModifyBits.FAILURE),
        ModifyBits.bits(3, " \t", ModifyBitsTest::bit, told::add));
    assertEquals(List.of("Entry gamma not found", "Entry a not found", "Nothing to set"), told);
  }

  @Test
  void minmatchTakesAbbreviationsOfAtLeastTheMinimum() {
    assertTrue(CLocale.minmatch("exi", "exit", 3));
    assertTrue(CLocale.minmatch("EXIT", "exit", 3));
    assertTrue(CLocale.minmatch("no", "no", 5)); // the whole name, however short
    assertFalse(CLocale.minmatch("ex", "exit", 3));
    assertFalse(CLocale.minmatch("exits", "exit", 3));
    assertFalse(CLocale.minmatch("", "exit", 1));
    assertTrue(CLocale.minmatch("", "exit", 0));
  }
}
