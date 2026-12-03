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
  void wrapsHugeNumbersLikeCAtoi() {
    assertEquals(DbRef.of(1), DbRef.parse("#4294967297"));
  }

  @Test
  void rejectsMalformedInputWithIllegalArgumentException() {
    String arabicIndicOne = String.valueOf((char) 0x661);
    for (String bad :
        new String[] {
          "", "#", "#-", "123", "#abc", "#12x", " #1", "#1 ", "#+5", "#" + arabicIndicOne
        }) {
      assertThrows(IllegalArgumentException.class, () -> DbRef.parse(bad), bad);
    }
  }

  @Test
  void isAValueRecord() {
    assertEquals(DbRef.of(7), new DbRef(7));
    assertEquals(7, DbRef.of(7).number());
    assertEquals("#7", DbRef.of(7).toString());
  }
}
