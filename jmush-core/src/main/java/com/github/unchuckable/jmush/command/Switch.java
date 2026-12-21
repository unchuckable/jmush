package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.List;

/**
 * One entry of a command's switch table, C's {@code NAMETAB}: a switch name, how much of it must be
 * typed ({@code minlen}), who may use it, and the key bits it adds.
 *
 * @param key the bits ORed into the handler's key, possibly with {@link #MULTIPLE}
 */
public record Switch(String name, int minLength, int perms, int key) {

  /** {@code SW_MULTIPLE}: may be combined with other switches. */
  public static final int MULTIPLE = 0x80000000;

  /** {@code SW_GOT_UNIQUE}: an alias's built-in switch already used up the unique slot. */
  public static final int GOT_UNIQUE = 0x40000000;

  /** {@code SW_NOEVAL}: the {@code /noeval} switch -- don't evaluate the arguments. */
  public static final int NOEVAL = 0x20000000;

  public static Switch of(String name, int minLength, int key) {
    return new Switch(name, minLength, CommandAccess.PUBLIC, key);
  }

  /** Whether it may be combined with other switches ({@link #MULTIPLE}). */
  boolean isMultiple() {
    return (key & MULTIPLE) != 0;
  }

  /** The bits it ORs into the handler's key: {@link #key} without {@link #MULTIPLE}. */
  int bits() {
    return key & ~MULTIPLE;
  }

  /**
   * {@code minmatch(typed, name, minlen)}: {@code typed} is a prefix of the name (ASCII case
   * ignored), at least {@code minLength} long unless it's the whole name.
   */
  boolean matches(String typed) {
    return CLocale.minmatch(typed, name, minLength);
  }

  /** The index of the first entry of {@code table} that {@code typed} {@link #matches}, or -1. */
  static int indexIn(List<Switch> table, String typed) {
    for (int i = 0; i < table.size(); i++) {
      if (table.get(i).matches(typed)) {
        return i;
      }
    }
    return -1;
  }

  /** The first entry of {@code table} that {@code typed} {@link #matches}, or null. */
  static Switch find(List<Switch> table, String typed) {
    int i = indexIn(table, typed);
    return i < 0 ? null : table.get(i);
  }
}
