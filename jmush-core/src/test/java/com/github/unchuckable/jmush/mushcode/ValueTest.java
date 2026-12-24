package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;
import org.junit.jupiter.api.Test;

public class ValueTest {

  @Test
  public void testEqualityIsByText() {
    assertEquals(Value.of("12"), Value.ofInt(12));
    assertEquals(Value.of("12").hashCode(), Value.ofInt(12).hashCode());
    assertNotEquals(Value.of("12"), Value.of("012"));
  }

  @Test
  public void testIntRoundTrip() {
    assertEquals("42", Value.ofInt(42).asString());
    assertEquals(42, Value.of("42").atoi());
    assertEquals(-7, Value.of("  -7  ").atoi());
  }

  @Test
  public void testDoubleFormatting() {
    // fval()'s exact rules, oracle-verified against add(x, 0):
    // %.6f, strip trailing fractional zeros (and a then-dangling '.'), normalize "-0" -> "0"
    assertEquals("100", Value.ofDouble(100).asString());
    assertEquals("100.5", Value.ofDouble(100.5).asString());
    assertEquals("120", Value.ofDouble(120).asString());
    assertEquals("1.123457", Value.ofDouble(1.123456789).asString());
    assertEquals("0", Value.ofDouble(-0.0000001).asString());
    assertEquals("0.3", Value.ofDouble(0.1 + 0.2).asString());
  }

  /** The path without BigDecimal rounds the exact binary value half-to-even, as BigDecimal does. */
  @Test
  public void testFormatFixedIsExact() {
    Random random = new Random(1);
    for (int decimals = 0; decimals <= 10; decimals++) {
      double power = Math.pow(10, decimals);
      for (double edge : new double[] {0, 0.5, 1, 1e9, Math.nextDown(1e9), 1e15, 1e300, 5e-324}) {
        assertFormatFixed(edge, decimals);
      }
      for (int i = 0; i < 20_000; i++) {
        double size = Math.pow(10, random.nextInt(24) - 12);
        assertFormatFixed(random.nextDouble() * size, decimals);
        // exact halves (ties), then the doubles nearest a decimal half and their neighbours
        assertFormatFixed(random.nextInt(1 << 20) / (double) (1 << random.nextInt(12)), decimals);
        double half = (random.nextInt(1_000_000) + 0.5) / power;
        assertFormatFixed(half, decimals);
        assertFormatFixed(Math.nextUp(half), decimals);
        assertFormatFixed(Math.nextDown(half), decimals);
      }
    }
  }

  private static void assertFormatFixed(double value, int decimals) {
    String expected =
        new BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString();
    assertEquals(expected, Value.formatFixed(value, decimals), () -> value + " at " + decimals);
    if (value != 0) {
      assertEquals("-" + expected, Value.formatFixed(-value, decimals));
    }
  }

  /** Reading a number out of a longer text sees nothing beyond its end. */
  @Test
  public void testAtofOfARangeIsAtofOfItsText() {
    Random random = new Random(1);
    String alphabet = "0123459..+-eExXpPaAnNiIfF \t|";
    for (int i = 0; i < 200_000; i++) {
      StringBuilder text = new StringBuilder();
      for (int k = random.nextInt(14); k >= 0; k--) {
        text.append(alphabet.charAt(random.nextInt(alphabet.length())));
      }
      String s = text.toString();
      int from = random.nextInt(s.length() + 1);
      int to = from + random.nextInt(s.length() - from + 1);
      assertEquals(CNumbers.atof(s.substring(from, to)), CNumbers.atof(s, from, to), s);
    }
    assertEquals(0.0, CNumbers.atof("nan", 0, 2));
    assertEquals(0.0, CNumbers.atof("0x1f", 0, 2));
    assertEquals(1.0, CNumbers.atof("1e5", 0, 2));
  }

  @Test
  public void testAtoi() {
    // C atoi() semantics: leading-integer-prefix only, stops at the first non-digit
    // (notably '.' -- no float parsing), 0 on anything that doesn't start looking like an
    // integer. Distinct from aton()'s float parsing -- oracle-verified via not(0.5) -> 1
    // (atoi("0.5") is 0, a different result than aton("0.5") != 0 would give).
    assertEquals(5L, Value.of("5abc").atoi());
    assertEquals(0L, Value.of("0.5").atoi());
    assertEquals(5L, Value.of(" 5").atoi());
    assertEquals(-5L, Value.of("-5").atoi());
    assertEquals(0L, Value.of("abc").atoi());
    assertEquals(0L, Value.of("").atoi());
  }

  @Test
  public void testOfDbRef() {
    assertEquals("#42", Value.ofDbRef(DbRef.of(42)).asString());
    assertEquals("#-1", Value.ofDbRef(DbRef.NOTHING).asString());
  }

  @Test
  public void testOfDbRefSharesInstancesUpToMaxDbref() {
    assertSame(Value.ofDbRef(7), Value.ofDbRef(DbRef.of(7)));
    assertSame(Value.ofDbRef(-1), Value.ofDbRef(-1));
    // past the initial table: grows
    assertSame(Value.ofDbRef(100_000), Value.ofDbRef(100_000));
    assertEquals("#100000", Value.ofDbRef(100_000).asString());
    assertEquals("#-3", Value.ofDbRef(-3).asString());
    // beyond any real dbref: not cached, still right
    assertEquals("#2147483647", Value.ofDbRef(Integer.MAX_VALUE).asString());
    assertEquals("#16777216", Value.ofDbRef(Database.MAX_DBREF + 1).asString());
  }
}
