package com.github.unchuckable.jmush.clib;

import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * {@code conf.c}'s {@code cf_modify_bits} loop with {@code cf_status_from_succfail}: each word of a
 * value (split at spaces and tabs, as {@code strtok(" \t")}) names a table entry, a leading {@code
 * !} clearing it; a word naming nothing is told "Entry X not found". The status is C's: {@link
 * #SUCCESS} if every word applied, {@link #PARTIAL} if some did, else {@link #FAILURE} -- after
 * "Nothing to set" if there were no words at all.
 */
public final class ModifyBits {

  /** Every word applied. */
  public static final int SUCCESS = 0;

  /** Some words applied, some named nothing. */
  public static final int PARTIAL = 1;

  /** No word applied. */
  public static final int FAILURE = -1;

  /** What one word does: false if {@code name} names no entry. */
  @FunctionalInterface
  public interface Word {
    boolean apply(String name, boolean clear);
  }

  /** Bits after {@link #bits}, and its status. */
  public record Result(int bits, int status) {}

  private ModifyBits() {}

  /** The loop: {@code word} for each word, the status returned. */
  public static int forEachWord(String value, Word word, Consumer<String> tell) {
    int success = 0;
    int failure = 0;
    int i = 0;
    int n = value.length();
    while (i < n) {
      while (i < n && isSeparator(value.charAt(i))) {
        i++;
      }
      int start = i;
      while (i < n && !isSeparator(value.charAt(i))) {
        i++;
      }
      if (start == i) {
        break;
      }
      boolean clear = value.charAt(start) == '!';
      String name = value.substring(clear ? start + 1 : start, i);
      if (word.apply(name, clear)) {
        success++;
      } else {
        tell.accept("Entry " + name + " not found");
        failure++;
      }
    }
    if (success > 0) {
      return failure == 0 ? SUCCESS : PARTIAL;
    }
    if (failure == 0) {
      tell.accept("Nothing to set");
    }
    return FAILURE;
  }

  /**
   * {@code bits} with each word's bit set or cleared; {@code lookup} gives a name's bit, 0 for no
   * entry.
   */
  public static Result bits(
      int bits, String value, ToIntFunction<String> lookup, Consumer<String> tell) {
    int[] result = {bits};
    int status =
        forEachWord(
            value,
            (name, clear) -> {
              int bit = lookup.applyAsInt(name);
              if (bit == 0) {
                return false;
              }
              result[0] = clear ? result[0] & ~bit : result[0] | bit;
              return true;
            },
            tell);
    return new Result(result[0], status);
  }

  private static boolean isSeparator(char c) {
    return c == ' ' || c == '\t';
  }
}
