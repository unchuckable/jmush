package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;

/**
 * MUSH glob matching, equivalent to {@code wild.c}'s {@code quick_wild()} (used by {@code
 * switch()}, {@code match()} and {@code strmatch()}): {@code *} matches any run of characters
 * including none, {@code ?} exactly one, and {@code \} makes the next pattern character literal (so
 * {@code a\*} matches only the text {@code a*}); a trailing, unpaired {@code \} is ignored. The
 * whole subject must match.
 *
 * <p>Comparison is case-insensitive for ASCII letters only, like C's {@code ToLower} macro -- so
 * unlike {@link Character#toLowerCase}, {@code Ä} and {@code ä} don't match. (Taken from the C
 * source: the oracle can't confirm it, because the server drops non-ASCII input.)
 *
 * <p>{@code quick_wild()} backtracks recursively, which is exponential on patterns like {@code
 * *a*a*a*a*b} against a long non-matching subject -- and here both pattern and subject are
 * user-supplied mushcode. This implementation computes the same yes/no answer with the classic
 * iterative algorithm: on a mismatch, resume just after the most recent {@code *}, consuming one
 * more subject character with it. That is O(pattern x subject) worst case, needs no recursion, and
 * is exact for glob patterns (only the latest {@code *} ever needs to be retried). Oracle-checked
 * against a few hundred random pattern/subject pairs (see the {@code wildcard-matching.json}
 * corpus).
 */
public final class WildcardMatcher {

  private WildcardMatcher() {
    // static helper class, do not instantiate
  }

  public static boolean matches(String pattern, String subject) {
    int p = 0;
    int s = 0;
    int starP = -1; // pattern index just after the latest '*', or -1 if none seen yet
    int starS = 0; // subject index that '*' was last resumed from
    while (s < subject.length()) {
      if (p < pattern.length() && pattern.charAt(p) == '*') {
        starP = ++p;
        starS = s;
        continue;
      }
      if (p < pattern.length() && matchesOne(pattern, p, subject.charAt(s))) {
        p += pattern.charAt(p) == '\\' ? 2 : 1;
        s++;
        continue;
      }
      if (starP < 0) {
        return false;
      }
      p = starP;
      s = ++starS;
    }
    // subject consumed: the rest of the pattern must be able to match nothing
    while (p < pattern.length()) {
      char c = pattern.charAt(p);
      if (c == '*') {
        p++;
      } else if (c == '\\' && p == pattern.length() - 1) {
        p++; // trailing unpaired backslash is ignored
      } else {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether the single pattern element at {@code p} (a {@code ?}, an escaped character, or a
   * literal character -- never {@code *}) matches subject character {@code c}.
   */
  private static boolean matchesOne(String pattern, int p, char c) {
    char pc = pattern.charAt(p);
    if (pc == '?') {
      return true;
    }
    if (pc == '\\') {
      if (p == pattern.length() - 1) {
        return false; // trailing backslash matches only the end of the subject
      }
      pc = pattern.charAt(p + 1);
    }
    return CLocale.toLower(pc) == CLocale.toLower(c);
  }

  /**
   * {@code wild()}: matches like {@link #matches} and returns what the wildcards matched -- each
   * {@code *} and {@code ?} in order, the first {@code max} of them ({@code null} for one that
   * matched nothing, as C frees those) -- or {@code null} if the subject doesn't match.
   *
   * <p>C's {@code wild1} backtracks, each {@code *} taking as little as lets the rest match, so the
   * captures are the lexicographically shortest assignment. This computes the same one without
   * exponential backtracking: a table of which pattern suffixes match which subject suffixes (rows
   * kept only after the capturing {@code *}s), then each capturing {@code *} takes the shortest
   * length whose rest can still match. O(pattern x subject) time.
   */
  public static String[] capture(String pattern, String subject, int max) {
    // tokens: a literal character, or -1 for ?, -2 for *
    int[] tokens = new int[pattern.length()];
    int count = 0;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c == '\\') {
        if (++i >= pattern.length()) {
          break; // a trailing backslash is ignored
        }
        tokens[count++] = pattern.charAt(i);
      } else {
        tokens[count++] = c == '?' ? ANY_ONE : c == '*' ? ANY_RUN : c;
      }
    }
    int length = subject.length();
    // which rows to keep: the one after each of the first max wildcards that is a *
    boolean[][] kept = new boolean[count + 1][];
    int wildcards = 0;
    for (int t = 0; t < count && wildcards < max; t++) {
      if (tokens[t] < 0) {
        wildcards++;
        if (tokens[t] == ANY_RUN) {
          kept[t + 1] = new boolean[length + 1];
        }
      }
    }
    boolean[] row = new boolean[length + 1];
    row[length] = true;
    if (kept[count] != null) {
      System.arraycopy(row, 0, kept[count], 0, length + 1);
    }
    boolean[] next = new boolean[length + 1];
    for (int t = count - 1; t >= 0; t--) {
      int token = tokens[t];
      if (token == ANY_RUN) {
        next[length] = row[length];
        for (int j = length - 1; j >= 0; j--) {
          next[j] = row[j] || next[j + 1];
        }
      } else {
        next[length] = false;
        for (int j = 0; j < length; j++) {
          next[j] = row[j + 1] && (token == ANY_ONE || lower(subject.charAt(j)) == lower(token));
        }
      }
      boolean[] swap = row;
      row = next;
      next = swap;
      if (kept[t] != null) {
        System.arraycopy(row, 0, kept[t], 0, length + 1);
      }
    }
    if (!row[0]) {
      return null;
    }
    String[] captures = new String[max];
    int position = 0;
    int captured = 0;
    for (int t = 0; t < count && captured < max; t++) {
      int token = tokens[t];
      if (token == ANY_RUN) {
        boolean[] rest = kept[t + 1];
        int end = position;
        while (!rest[end]) {
          end++;
        }
        captures[captured++] = end > position ? subject.substring(position, end) : null;
        position = end;
      } else if (token == ANY_ONE) {
        captures[captured++] = String.valueOf(subject.charAt(position++));
      } else {
        position++;
      }
    }
    return captures;
  }

  private static final int ANY_ONE = -1;
  private static final int ANY_RUN = -2;

  private static int lower(int c) {
    return c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c;
  }
}
