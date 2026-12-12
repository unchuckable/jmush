package com.github.unchuckable.jmush.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * The flag sets {@code cf_set_flags} configures ({@code mudconf.*_flags}): what {@code create_obj}
 * gives each new object of a type, and what a change of owner strips ({@code stripped_flags}). Each
 * enum constant holds its directive and C's default ({@code cf_init}); the database holds the
 * configured sets ({@link Database#defaultFlags}).
 */
public enum DefaultFlags {
  PLAYER("player_flags", EnumSet.noneOf(Flag.class)),
  ROOM("room_flags", EnumSet.noneOf(Flag.class)),
  EXIT("exit_flags", EnumSet.noneOf(Flag.class)),
  THING("thing_flags", EnumSet.noneOf(Flag.class)),
  ROBOT("robot_flags", EnumSet.of(Flag.ROBOT)),
  STRIPPED(
      "stripped_flags",
      EnumSet.of(
          Flag.IMMORTAL,
          Flag.INHERIT,
          Flag.ROYALTY,
          Flag.WIZARD,
          Flag.BLIND,
          Flag.CONNECTED,
          Flag.GAGGED,
          Flag.HEAD,
          Flag.SLAVE,
          Flag.STAFF,
          Flag.STOP,
          Flag.SUSPECT,
          Flag.UNINSPECTED));

  private final String directive;
  private final Set<Flag> cDefault;

  DefaultFlags(String directive, Set<Flag> cDefault) {
    this.directive = directive;
    this.cDefault = cDefault;
  }

  /** The configuration directive that sets it. */
  public String directive() {
    return directive;
  }

  /** C's default, a fresh copy. */
  public EnumSet<Flag> cDefault() {
    return cDefault.isEmpty() ? EnumSet.noneOf(Flag.class) : EnumSet.copyOf(cDefault);
  }

  /** The set a new object of {@code type} starts with (a robot's is {@link #ROBOT}). */
  public static DefaultFlags forType(ObjectType type) {
    return switch (type) {
      case ROOM -> ROOM;
      case EXIT -> EXIT;
      case PLAYER -> PLAYER;
      default -> THING;
    };
  }
}
