package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.CLocale;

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

  /** {@code minmatch(typed, name, minlen)}: {@code typed} is a long enough prefix of the name. */
  boolean matches(String typed) {
    int i = 0;
    int min = minLength;
    while (i < typed.length()
        && i < name.length()
        && CLocale.toLower(typed.charAt(i)) == CLocale.toLower(name.charAt(i))) {
      i++;
      min--;
    }
    if (i < typed.length()) {
      return false;
    }
    return i == name.length() || min <= 0;
  }
}
