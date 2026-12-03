package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
  void registerWritesStopAtLbuf() {
    CommandState state = new CommandState();
    state.setRegister(0, Value.of("a".repeat(Lbuf.MAX_LENGTH + 100)));
    assertEquals(Lbuf.MAX_LENGTH, state.getRegister(0).asString().length());
  }

  @Test
  void registerSnapshotRestores() {
    CommandState state = new CommandState();
    state.setRegister(1, Value.of("before"));
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    state.setRegister(1, Value.of("after"));
    state.setRegister(2, Value.of("new"));
    state.restoreRegisters(saved);
    assertEquals("before", state.getRegister(1).asString());
    assertEquals("", state.getRegister(2).asString());
  }

  @Test
  void notificationsAreCappedPerTargetAtOutputLimit() {
    DbRef one = DbRef.parse("#1");
    DbRef two = DbRef.parse("#2");
    CommandState state = new CommandState(CommandState.Limits.DEFAULT, 100);
    state.notify(two, "kept"); // another target's queue is separate
    for (int i = 0; i < 20; i++) {
      state.notify(one, String.format("%08d", i)); // 10 bytes each with the CRLF
    }
    List<CommandState.Notification> all = state.notifications();
    assertEquals(11, all.size());
    assertEquals("kept", all.get(0).message());
    assertEquals("00000010", all.get(1).message()); // the oldest ten were dropped
    assertEquals("00000019", all.get(10).message());
    assertEquals(100, state.outputLost(one));
    assertEquals(0, state.outputLost(two));
  }

  @Test
  void anOversizedNotificationIsStillQueued() {
    DbRef one = DbRef.parse("#1");
    CommandState state = new CommandState(CommandState.Limits.DEFAULT, 10);
    state.notify(one, "first");
    state.notify(one, "much longer than the limit");
    List<CommandState.Notification> all = state.notifications();
    assertEquals(1, all.size());
    assertEquals("much longer than the limit", all.get(0).message());
  }

  @Test
  void manyNotificationsStayBounded() {
    ExecutionContext ctx = ExecutionContext.forCommand(PLAYER);
    String line = "x".repeat(1000);
    for (int i = 0; i < 10_000; i++) {
      ctx.command().notify(PLAYER.getDbRef(), line);
    }
    int bytes = 0;
    for (CommandState.Notification n : ctx.command().notifications()) {
      bytes += n.message().length() + 2;
    }
    assertEquals(16, ctx.command().notifications().size());
    assertFalse(bytes > CommandState.DEFAULT_OUTPUT_LIMIT);
  }

  @Test
  void builderRequiresExecutorAndEnactor() {
    assertThrows(NullPointerException.class, () -> ExecutionContext.builder().build());
    assertThrows(
        NullPointerException.class, () -> ExecutionContext.builder().executor(PLAYER).build());
    assertThrows(
        NullPointerException.class, () -> ExecutionContext.builder().enactor(PLAYER).build());
    ExecutionContext ctx = ExecutionContext.builder().executor(THING).enactor(PLAYER).build();
    assertSame(THING, ctx.getExecutor());
    assertSame(PLAYER, ctx.getEnactor());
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
