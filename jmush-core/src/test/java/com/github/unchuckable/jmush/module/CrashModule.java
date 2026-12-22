package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.MushCommand;

/**
 * A module on the test class path ({@code META-INF/services}) whose {@code crash} command fails as
 * a bug in jmush would. With {@code crash_start yes} no server starts: it fails as a module built
 * for another jmush does.
 */
public final class CrashModule implements MushModule {

  @Override
  public String name() {
    return "crash";
  }

  @Override
  public void install(ModuleContext context) {
    if (context.setting("crash_start", "no", "whether the server fails to start").equals("yes")) {
      throw new NoSuchMethodError("gone in this jmush");
    }
    context.commands(Commands.class);
  }

  static final class Commands {
    private Commands() {}

    @MushCommand(name = "crash", perms = CommandAccess.WIZARD, callSequence = CallSequence.NO_ARGS)
    private static void crash() {
      throw new IllegalStateException("a bug");
    }
  }
}
