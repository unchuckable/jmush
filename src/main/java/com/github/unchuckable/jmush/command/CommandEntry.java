package com.github.unchuckable.jmush.command;

import java.util.List;

/**
 * A built-in command: C's {@code CMDENT} -- name, switch table, permissions ({@link
 * CommandAccess}), the key its handler gets ({@code extra}), calling sequence ({@link
 * CallSequence}) and handler.
 */
public record CommandEntry(
    String name,
    List<Switch> switches,
    int perms,
    int key,
    int callSequence,
    CommandHandler handler) {

  public CommandEntry {
    switches = List.copyOf(switches);
  }

  /** C's {@code search_nametab} over the switch table: the switch {@code typed} names, or null. */
  public Switch findSwitch(String typed) {
    for (Switch sw : switches) {
      if (sw.matches(typed)) {
        return sw;
      }
    }
    return null;
  }

  /** Whether the command has the calling-sequence bit {@code bit}. */
  public boolean has(int bit) {
    return (callSequence & bit) != 0;
  }
}
