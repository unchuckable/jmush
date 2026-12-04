package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/** A module on the test class path ({@code META-INF/services}): one of everything. */
public final class EchoModule implements MushModule {

  /** The per-game state: what {@code echofn()} answers. */
  record State(String greeting) {}

  @Override
  public String name() {
    return "echo";
  }

  @Override
  public void install(ModuleContext context) {
    context.state(
        State.class, new State(context.setting("echo_greeting", "hello", "echofn()'s answer")));
    context.setting("public_channel"); // a catalog directive, claimed
    context.functions(Functions.class);
    context.commands(
        CommandEntry.builder()
            .name("@echo")
            .callSequence(CallSequence.ONE_ARG | CallSequence.INTERP)
            .handler(call -> Notify.notify(call.ctx(), call.player(), "echo: " + call.arg1()))
            .build());
    context.lineHandler(
        (ctx, line) -> {
          if (!line.startsWith("=")) {
            return false;
          }
          Notify.notify(ctx, ctx.getExecutor(), "line: " + line.substring(1));
          return true;
        });
  }

  /** {@code echofn()}. */
  public static final class Functions {
    private Functions() {}

    @MushFunction(name = "echofn")
    public static Value echofn(ExecutionContext ctx) {
      return Value.of(ctx.database().extension(State.class).greeting());
    }
  }
}
