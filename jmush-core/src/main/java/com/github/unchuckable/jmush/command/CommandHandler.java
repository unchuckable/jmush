package com.github.unchuckable.jmush.command;

/** A built-in command's body: C's {@code CMDENT} handler. */
@FunctionalInterface
public interface CommandHandler {
  void handle(CommandCall call);
}
