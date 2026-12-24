package com.github.unchuckable.jmush.mushcode.functions;

/**
 * What a built-in's result means whenever it succeeds, so a script can have it as its own type. To
 * mushcode every result is text; {@code LuaCall} says what a script gets for each kind, and for a
 * result that isn't of the declared one.
 */
public enum ResultKind {
  /** Anything: the text itself. */
  TEXT,
  /** A number; {@code #-1} or nothing for none. */
  NUMBER,
  /** Where something was found, counting from 1; {@code 0} or {@code #-1} for nowhere. */
  POSITION,
  /** {@code 1} or {@code 0}, as an answer rather than a count. */
  BOOLEAN,
  /** One dbref; {@code #-1} for none. */
  DBREF,
  /** A {@link com.github.unchuckable.jmush.mushcode.ListValue}. */
  LIST
}
