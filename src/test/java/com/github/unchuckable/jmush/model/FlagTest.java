package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class FlagTest {

  @Test
  void lookupBySymbolIsCaseSensitive() {
    assertEquals(Optional.of(Flag.WIZARD), Flag.forSymbol('W'));
    assertEquals(Optional.of(Flag.STAFF), Flag.forSymbol('w'));
    assertTrue(Flag.forSymbol('#').isEmpty());
  }

  @Test
  void everyFlagRoundTrips() {
    for (Flag flag : Flag.values()) {
      assertEquals(Optional.of(flag), Flag.forSymbol(flag.getSymbol()));
    }
  }
}
