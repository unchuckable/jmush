package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SetFunctionsTest {

  @Test
  void floatSortPutsNanLast() {
    // deliberate divergence from C, which yields "nan 1 2 nan 0" -- see SetFunctions.compareFloat
    assertEquals(
        List.of("0", "1", "2", "nan", "nan"),
        SetFunctions.sortList(List.of("nan", "2", "1", "nan", "0"), SetFunctions.ListType.FLOAT));
  }

  @Test
  void floatSortTreatsNegativeZeroAsEqual() {
    assertEquals(
        List.of("0", "-0", "0.0"),
        SetFunctions.sortList(List.of("0", "-0", "0.0"), SetFunctions.ListType.FLOAT));
  }

  @Test
  void largeNanListDoesNotThrow() {
    List<String> items = new ArrayList<>();
    for (int i = 0; i < 2000; i++) {
      items.add(i % 3 == 0 ? "nan" : String.valueOf((i * 7919) % 1000));
    }
    List<String> sorted = SetFunctions.sortList(items, SetFunctions.ListType.FLOAT);
    assertEquals("nan", sorted.get(sorted.size() - 1));
    assertEquals("0", sorted.get(0));
  }
}
