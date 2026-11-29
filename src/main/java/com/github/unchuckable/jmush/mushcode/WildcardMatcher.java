package com.github.unchuckable.jmush.mushcode;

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
    return toLowerAscii(pc) == toLowerAscii(c);
  }

  private static char toLowerAscii(char c) {
    return c >= 'A' && c <= 'Z' ? (char) (c - 'A' + 'a') : c;
  }
}
