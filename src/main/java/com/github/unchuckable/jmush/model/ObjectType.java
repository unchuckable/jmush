package com.github.unchuckable.jmush.model;

/**
 * An object's type ({@code flags.h}'s {@code TYPE_*}, {@code flags.c}'s {@code object_types}).
 * {@link #isGood()} is C's {@code Good_obj} type test ({@code Typeof(x) < GOODTYPE}): everything
 * but {@link #GARBAGE}. {@link #letter()} is what {@code flags()} shows first (none for a thing)
 * and what {@code andflags()}/{@code orflags()} accept -- including a space for {@link #THING}.
 */
public enum ObjectType {
  ROOM('R', Fields.CONTENTS | Fields.EXITS | Fields.DROPTO | Fields.HOME),
  THING(' ', Fields.CONTENTS | Fields.LOCATION | Fields.EXITS | Fields.HOME | Fields.SIBLINGS),
  EXIT('E', Fields.SIBLINGS),
  PLAYER(
      'P',
      Fields.CONTENTS
          | Fields.LOCATION
          | Fields.EXITS
          | Fields.HOME
          | Fields.OWNER
          | Fields.SIBLINGS),
  /** {@code TYPE_ZONE}, listed as {@code TYPE5} with letter {@code +}, God-only. */
  ZONE('+', 0),
  GARBAGE('_', Fields.CONTENTS | Fields.LOCATION | Fields.EXITS | Fields.HOME | Fields.SIBLINGS);

  /**
   * {@code object_types[].flags}: which of the location fields (see {@code MushObject}) a type
   * uses.
   */
  private static final class Fields {
    static final int CONTENTS = 1;
    static final int LOCATION = 2;
    static final int EXITS = 4;
    static final int HOME = 8;
    static final int DROPTO = 16;
    static final int OWNER = 32;
    static final int SIBLINGS = 64;
  }

  private final char letter;
  private final int fields;

  ObjectType(char letter, int fields) {
    this.letter = letter;
    this.fields = fields;
  }

  /** {@code Has_contents}: holds other objects (rooms, things, players). */
  public boolean hasContents() {
    return (fields & Fields.CONTENTS) != 0;
  }

  /** {@code Has_location}: is somewhere (things, players) -- not rooms, not exits. */
  public boolean hasLocation() {
    return (fields & Fields.LOCATION) != 0;
  }

  /** {@code Has_exits}: has an exit list (rooms, things, players). */
  public boolean hasExits() {
    return (fields & Fields.EXITS) != 0;
  }

  /** {@code Has_home}: has a home link (rooms too, though they never use it). */
  public boolean hasHome() {
    return (fields & Fields.HOME) != 0;
  }

  /** {@code Has_dropto}: rooms. */
  public boolean hasDropto() {
    return (fields & Fields.DROPTO) != 0;
  }

  /** {@code Has_siblings}: is a member of a contents or exits list (things, players, exits). */
  public boolean hasSiblings() {
    return (fields & Fields.SIBLINGS) != 0;
  }

  public char letter() {
    return letter;
  }

  public boolean isGood() {
    return this != GARBAGE;
  }
}
