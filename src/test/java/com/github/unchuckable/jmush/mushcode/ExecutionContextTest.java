package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ExecutionContextTest {

  @Test
  void unsetRegisterReadsAsEmpty() {
    assertEquals("", new ExecutionContext().getRegister(0).asString());
  }

  @Test
  void setRegisterRoundTrips() {
    ExecutionContext ctx = new ExecutionContext();
    ctx.setRegister(9, Value.of("x"));
    assertEquals("x", ctx.getRegister(9).asString());
  }

  @Test
  void outOfRangeRegisterThrows() {
    ExecutionContext ctx = new ExecutionContext();
    assertThrows(IndexOutOfBoundsException.class, () -> ctx.getRegister(-1));
    assertThrows(
        IndexOutOfBoundsException.class,
        () -> ctx.setRegister(ExecutionContext.REGISTER_COUNT, Value.of("x")));
  }
}
