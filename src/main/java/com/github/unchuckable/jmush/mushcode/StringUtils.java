package com.github.unchuckable.jmush.mushcode;

import java.util.Map;
import java.util.Set;

public class StringUtils {

  public interface CharPredicate {
    boolean apply(char character);
  }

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

  public static int findIndexOf(char terminator, String string, int start) {
    return findIndexOfPredicate(c -> c == terminator, string, start, string.length(), STD_NESTINGS);
  }

  public static int findIndexOf(char terminator, String string, int start, int end) {
    return findIndexOfPredicate(c -> c == terminator, string, start, end, STD_NESTINGS);
  }

  public static int findIndexOf(
      char terminator, String string, int start, int end, Map<Character, Character> nesting) {
    return findIndexOfPredicate(c -> c == terminator, string, start, end, nesting);
  }

  public static int findIndexOfSet(
      Set<Character> terminators,
      String string,
      int start,
      int end,
      Map<Character, Character> nesting) {
    return findIndexOfPredicate(terminators::contains, string, start, end, nesting);
  }

  public static int findIndexOfPredicate(
      CharPredicate predicate,
      String string,
      int start,
      int end,
      Map<Character, Character> nesting) {
    for (int i = start; i < end; i++) {
      char currentChar = string.charAt(i);

      if (predicate.apply(currentChar)) {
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
