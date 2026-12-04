package com.github.unchuckable.jmush.command;

import java.util.ArrayList;
import java.util.List;

/** The ported built-in commands, for {@link CommandTable#of}. */
public final class BuiltinCommands {

  private BuiltinCommands() {
    // static helpers, do not instantiate
  }

  /** Every ported command, in no particular order (names are unique). */
  public static List<CommandEntry> all() {
    List<CommandEntry> all = new ArrayList<>();
    all.addAll(SpeechCommands.commands());
    all.addAll(ConnectionCommands.commands());
    return List.copyOf(all);
  }
}
