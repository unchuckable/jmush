package com.github.unchuckable.jmush.command;

/**
 * {@code @shutdown/abort}, C's {@code abort()}: ends the server the way a bug would, so nothing is
 * saved over the last checkpoint and the state is written to the crash dump instead of a core.
 */
public final class AbortedException extends RuntimeException {

  private static final long serialVersionUID = 1;

  AbortedException(String message) {
    super(message);
  }
}
