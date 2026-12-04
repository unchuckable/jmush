package com.github.unchuckable.jmush.command;

/** {@code command.h}'s {@code CS_*} calling-sequence bits: argument shape and evaluation. */
public final class CallSequence {

  /** {@code <cmd>}. */
  public static final int NO_ARGS = 0x0000;

  /** {@code <cmd> <arg>}. */
  public static final int ONE_ARG = 0x0001;

  /** {@code <cmd> <arg1> = <arg2>}. */
  public static final int TWO_ARG = 0x0002;

  public static final int NARG_MASK = 0x0003;

  /** The second argument is a comma-separated list. */
  public static final int ARGV = 0x0004;

  /** Evaluate the (last) argument. */
  public static final int INTERP = 0x0010;

  /** Never evaluate the (last) argument, not even when queued. */
  public static final int NOINTERP = 0x0020;

  public static final int CAUSE = 0x0040;

  /** The handler gets the unparsed command line. */
  public static final int UNPARSE = 0x0080;

  /** The handler gets the command's own arguments ({@code %0}-{@code %9}). */
  public static final int CMDARG = 0x0100;

  /** Strip braces even when not evaluating. */
  public static final int STRIP = 0x0200;

  /** Strip braces around the whole argument only. */
  public static final int STRIP_AROUND = 0x0400;

  public static final int ADDED = 0x0800;

  /** A single-character lead-in ({@code "}, {@code :}, {@code &}, ...). */
  public static final int LEADIN = 0x1000;

  public static final int PRESERVE = 0x2000;

  /** The arguments aren't space-compressed. */
  public static final int NOSQUISH = 0x4000;

  /** {@code command()} may call it. */
  public static final int FUNCTION = 0x8000;

  private CallSequence() {
    // constants only
  }
}
