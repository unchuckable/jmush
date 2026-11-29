package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class DbRefTest {

  @Test
  void parsesCanonicalForm() {
    assertEquals(DbRef.of(123), DbRef.parse("#123"));
    assertEquals(DbRef.NOTHING, DbRef.parse("#-1"));
  }

  @Test
  void rejectsMalformedInputWithIllegalArgumentException() {
    for (String bad : new String[] {"", "#", "123", "#abc", "#12x", " #1", "#99999999999"}) {
      assertThrows(IllegalArgumentException.class, () -> DbRef.parse(bad), bad);
    }
  }
}
