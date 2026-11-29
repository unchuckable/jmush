package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExecutionContextTest {

  private static final MushObject PLAYER =
      new MushObject().setName("P").setDbRef(DbRef.parse("#1"));
  private static final MushObject THING = new MushObject().setName("T").setDbRef(DbRef.parse("#2"));

  @Test
  void unsetRegisterReadsAsEmpty() {
    assertEquals("", new CommandState().getRegister(0).asString());
  }

  @Test
  void setRegisterRoundTrips() {
    CommandState state = new CommandState();
    state.setRegister(9, Value.of("x"));
    assertEquals("x", state.getRegister(9).asString());
  }

  @Test
  void outOfRangeRegisterThrows() {
    CommandState state = new CommandState();
    assertThrows(IndexOutOfBoundsException.class, () -> state.getRegister(-1));
    assertThrows(
        IndexOutOfBoundsException.class,
        () -> state.setRegister(CommandState.REGISTER_COUNT, Value.of("x")));
  }

  @Test
  void topLevelCommandHasPlayerAsBothRolesAndNoArguments() {
    ExecutionContext ctx = ExecutionContext.forCommand(PLAYER);
    assertSame(PLAYER, ctx.getExecutor());
    assertSame(PLAYER, ctx.getEnactor());
    assertEquals(0, ctx.argumentCount());
    assertEquals("", ctx.getArgument(0).asString());
  }

  @Test
  void nestedFrameSharesCommandStateAndKeepsEnactor() {
    ExecutionContext top = ExecutionContext.forCommand(PLAYER);
    ExecutionContext nested = top.withFrame(THING, List.of(Value.of("a"), Value.of("b")));
    assertSame(THING, nested.getExecutor());
    assertSame(PLAYER, nested.getEnactor());
    assertSame(top.command(), nested.command());
    assertEquals("b", nested.getArgument(1).asString());
    assertEquals("", nested.getArgument(2).asString());
    nested.command().setRegister(0, Value.of("set inside"));
    assertEquals("set inside", top.command().getRegister(0).asString());
  }

  @Test
  void separateCommandsDoNotShareState() {
    ExecutionContext first = ExecutionContext.forCommand(PLAYER);
    first.command().setRegister(0, Value.of("x"));
    assertEquals("", ExecutionContext.forCommand(PLAYER).command().getRegister(0).asString());
  }
}
