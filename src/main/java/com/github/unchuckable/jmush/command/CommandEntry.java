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

  /** Whether the command has the calling-sequence bit {@code bit}. */
  public boolean has(int bit) {
    return (callSequence & bit) != 0;
  }
}
