package com.github.unchuckable.jmush.mushcode;

import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * Scanning helpers for the mushcode tokenizer: finding a delimiter while skipping over nested
 * brackets and escapes, the way eval.c's {@code parse_to}/{@code parse_arglist} do.
 */
public final class StringUtils {

  /** The bracket pairs a delimiter search skips over: {@code ()}, {@code []}, {@code {}}. */
  public static final Map<Character, Character> STD_NESTINGS = Map.of('(', ')', '[', ']', '{', '}');

  private StringUtils() {
    // static helper class, do not instantiate
  }

  /**
   * Uppercases only the first character of {@code s} (a no-op via {@link Character#toUpperCase} if
   * it isn't a cased letter), leaving the rest unchanged; {@code ""} stays {@code ""}. Shared by
   * {@code capstr()} and the uppercase-substitution-letter convention ({@code %N} vs {@code %n}).
   */
  public static String capitalize(String s) {
    if (s.isEmpty()) {
      return s;
    }
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /**
   * Index of the first {@code terminator} in {@code string} at or after {@code start} that isn't
   * escaped ({@code \\} or {@code %} skips the next character) or inside a nested {@link
   * #STD_NESTINGS} pair; {@code -1} if there is none.
   */
  public static int findIndexOf(char terminator, String string, int start) {
    return findIndexOfPredicate(c -> c == terminator, string, start, string.length(), STD_NESTINGS);
  }

  /** Like {@link #findIndexOf(char, String, int)}, but only searches up to {@code end}. */
  public static int findIndexOf(char terminator, String string, int start, int end) {
    return findIndexOfPredicate(c -> c == terminator, string, start, end, STD_NESTINGS);
  }

  /** Like {@link #findIndexOf(char, String, int, int)}, with a custom set of nesting pairs. */
  public static int findIndexOf(
      char terminator, String string, int start, int end, Map<Character, Character> nesting) {
    return findIndexOfPredicate(c -> c == terminator, string, start, end, nesting);
  }

  /**
   * Like {@link #findIndexOf(char, String, int, int, Map)}, stopping at any of {@code terminators}.
   */
  public static int findIndexOfSet(
      Set<Character> terminators,
      String string,
      int start,
      int end,
      Map<Character, Character> nesting) {
    return findIndexOfPredicate(c -> terminators.contains((char) c), string, start, end, nesting);
  }

  /**
   * The general form: index of the first character in {@code [start, end)} matching {@code
   * predicate} that isn't escaped or inside a nested pair from {@code nesting}; {@code -1} if none
   * (including when a nested pair is left unclosed).
   */
  public static int findIndexOfPredicate(
      IntPredicate predicate,
      String string,
      int start,
      int end,
      Map<Character, Character> nesting) {
    for (int i = start; i < end; i++) {
      char currentChar = string.charAt(i);

      if (predicate.test(currentChar)) {
        return i;
      }

      if (currentChar == '\\' || currentChar == '%') {
        i++;
        continue;
      }

      Character nestingEnd = nesting.get(currentChar);
      if (nestingEnd != null) {
        i = findIndexOf(nestingEnd, string, i + 1, end, nesting);
        if (i == -1) {
          break;
        }
      }
    }

    return -1;
  }
}
