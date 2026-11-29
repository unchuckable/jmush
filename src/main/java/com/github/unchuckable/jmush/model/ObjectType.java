package com.github.unchuckable.jmush.model;

/**
 * An object's type ({@code flags.h}'s {@code TYPE_*}, {@code flags.c}'s {@code object_types}).
 * {@link #isGood()} is C's {@code Good_obj} type test ({@code Typeof(x) < GOODTYPE}): everything
 * but {@link #GARBAGE}. {@link #letter()} is what {@code flags()} shows first (none for a thing)
 * and what {@code andflags()}/{@code orflags()} accept -- including a space for {@link #THING}.
 */
public enum ObjectType {
  ROOM('R'),
  THING(' '),
  EXIT('E'),
  PLAYER('P'),
  /** {@code TYPE_ZONE}, listed as {@code TYPE5} with letter {@code +}, God-only. */
  ZONE('+'),
  GARBAGE('_');

  private final char letter;

  ObjectType(char letter) {
    this.letter = letter;
  }

  public char letter() {
    return letter;
  }

  public boolean isGood() {
    return this != GARBAGE;
  }
}
