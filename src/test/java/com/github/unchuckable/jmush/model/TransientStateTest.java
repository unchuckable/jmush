package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The limit counters' C drift, which the oracle (at the default limits of 50) can't show for
 * stacks: {@code stack_limit} only stops a push while the count is at the limit, and the count is
 * only ever raised by the push that starts a stack.
 */
class TransientStateTest {

  @Test
  void stackSizeIsHardCappedDespiteTheDrift() {
    TransientState state = new TransientState();
    for (int i = 0; i < 3000; i++) {
      state.push(Integer.toString(i), 50); // the drifting count never passes 1
    }
    assertEquals(TransientState.HARD_LIMIT_FLOOR, state.stackSize());
    assertEquals("999", state.stackItem(0));
  }

  @Test
  void aLargerConfiguredStackLimitRaisesTheHardCap() {
    TransientState state = new TransientState();
    for (int i = 0; i < 3000; i++) {
      state.push(Integer.toString(i), 2000);
    }
    assertEquals(2000, TransientState.hardLimit(2000));
    assertEquals(2000, state.stackSize());
  }

  @Test
  void variableCountIsHardCappedDespiteTheDrift() {
    TransientState state = new TransientState();
    List<String> unset = new java.util.ArrayList<>();
    for (int i = 0; i < 5000; i++) {
      unset.add("nothing" + i);
    }
    state.clearVariables(unset); // C's count goes to -5000
    for (int i = 0; i < 3000; i++) {
      state.setVariable("v" + i, "x", 50);
    }
    assertEquals(TransientState.HARD_LIMIT_FLOOR, state.variableNames().size());
    state.setVariable("v0", "changed", 50); // existing variables can still change
    assertEquals("changed", state.variable("v0"));
  }

  @Test
  void stackLimitOfOneStopsTheSecondPush() {
    TransientState state = new TransientState();
    state.push("a", 1);
    state.push("b", 1);
    assertEquals(1, state.stackSize());
    assertEquals("a", state.stackItem(0));
  }

  @Test
  void poppingTheLastItemSubtractsTwiceSoTheLimitStopsBiting() {
    TransientState state = new TransientState();
    state.push("a", 1);
    state.remove(0, 1); // count 1 -> -1
    state.push("b", 1); // a new stack: count 0
    state.push("c", 1); // not counted
    state.push("d", 1);
    assertEquals(3, state.stackSize());
    assertEquals(List.of("d", "c"), state.remove(0, 2));
  }

  @Test
  void stackLimitZeroRefusesEveryPush() {
    TransientState state = new TransientState();
    state.push("a", 0);
    assertEquals(0, state.stackSize());
  }

  @Test
  void clearingAnEmptyStackKeepsTheDriftedCount() {
    TransientState state = new TransientState();
    state.push("a", 1);
    state.remove(0, 1); // count -1
    state.clearStack(); // no stack: count stays -1
    state.push("b", 1); // count 0
    state.push("c", 1);
    assertEquals(2, state.stackSize());
    state.clearStack(); // count 0
    state.push("d", 1); // count 1
    state.push("e", 1);
    assertEquals(1, state.stackSize());
  }

  @Test
  void stackItemsCountFromTheTop() {
    TransientState state = new TransientState();
    state.push("a", 50);
    state.push("b", 50);
    assertEquals("b", state.stackItem(0));
    assertEquals("a", state.stackItem(1));
    assertNull(state.stackItem(2));
    assertNull(state.stackItem(-1));
  }

  @Test
  void variableLimitCountsNewNamesOnly() {
    TransientState state = new TransientState();
    state.setVariable("a", "1", 1);
    state.setVariable("b", "2", 1);
    state.setVariable("a", "3", 1);
    assertEquals("3", state.variable("a"));
    assertNull(state.variable("b"));
  }

  @Test
  void clearingUnsetVariablesLetsTheCountGoNegative() {
    TransientState state = new TransientState();
    state.clearVariables(List.of("x", "y"));
    state.setVariable("a", "1", 1);
    state.setVariable("b", "1", 1);
    state.setVariable("c", "1", 1);
    assertEquals(3, state.variableNames().size());
    state.setVariable("d", "1", 1);
    assertNull(state.variable("d"));
  }

  @Test
  void variableKeysAreLowercasedAndCutToTheDbrefsKeyLength() {
    MushObject one = new MushObject().setDbRef(DbRef.of(1));
    MushObject big = new MushObject().setDbRef(DbRef.of(12345));
    String name = "A".repeat(70);
    assertEquals("a".repeat(61), TransientState.variableKey(one, name));
    assertEquals("a".repeat(57), TransientState.variableKey(big, name));
    String lower = "abc";
    assertEquals(lower, TransientState.variableKey(one, lower));
  }
}
