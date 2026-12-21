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
    return Switch.find(switches, typed);
  }

  /** A builder: no switches, no permission bits, key 0 and no arguments unless set. */
  public static Builder builder() {
    return new Builder();
  }

  /** Builds a {@link CommandEntry}, e.g. for a module's commands. */
  public static final class Builder {
    private String name;
    private List<Switch> switches = List.of();
    private int perms;
    private int key;
    private int callSequence = CallSequence.NO_ARGS;
    private CommandHandler handler;

    private Builder() {}

    /** The name as typed, lowercase (e.g. {@code @ccreate}). */
    public Builder name(String name) {
      this.name = name;
      return this;
    }

    public Builder switches(List<Switch> switches) {
      this.switches = switches;
      return this;
    }

    /** {@link CommandAccess} bits. */
    public Builder perms(int perms) {
      this.perms = perms;
      return this;
    }

    /** The key the handler gets ({@code extra}), switches' bits added. */
    public Builder key(int key) {
      this.key = key;
      return this;
    }

    /** {@link CallSequence} bits. */
    public Builder callSequence(int callSequence) {
      this.callSequence = callSequence;
      return this;
    }

    public Builder handler(CommandHandler handler) {
      this.handler = handler;
      return this;
    }

    public CommandEntry build() {
      if (name == null || handler == null) {
        throw new IllegalStateException("a command needs a name and a handler");
      }
      return new CommandEntry(name, switches, perms, key, callSequence, handler);
    }
  }

  /** This command with the switch table {@code switches}. */
  public CommandEntry withSwitches(List<Switch> switches) {
    return new CommandEntry(name, switches, perms, key, callSequence, handler);
  }

  /** This command with the permission bits {@code perms}. */
  public CommandEntry withPerms(int perms) {
    return new CommandEntry(name, switches, perms, key, callSequence, handler);
  }

  /** This command with the handler {@code handler}. */
  public CommandEntry withHandler(CommandHandler handler) {
    return new CommandEntry(name, switches, perms, key, callSequence, handler);
  }

  /** Whether the command has the calling-sequence bit {@code bit}. */
  public boolean has(int bit) {
    return (callSequence & bit) != 0;
  }
}
