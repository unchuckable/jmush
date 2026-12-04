package com.github.unchuckable.jmush.command;

import java.util.ArrayList;
import java.util.List;

/** The ported built-in commands, for {@link CommandTable#of}. */
public final class BuiltinCommands {

  private BuiltinCommands() {
    // static helpers, do not instantiate
  }

  /**
   * Every ported command, the attribute-setting {@code @<attr>} commands first: C adds those before
   * the built-in table, and the first name wins.
   */
  public static List<CommandEntry> all() {
    List<CommandEntry> all = new ArrayList<>(SetCommands.attributeCommands());
    all.addAll(SetCommands.commands());
    all.addAll(BuildCommands.commands());
    all.addAll(ChownCommands.commands());
    all.addAll(DestroyCommands.commands());
    all.addAll(MoveCommands.commands());
    all.addAll(QueueCommands.commands());
    all.addAll(SpeechCommands.commands());
    all.addAll(ConnectionCommands.commands());
    return List.copyOf(all);
  }
}
