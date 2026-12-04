package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@link WildcardMatcher#capture} against a literal port of {@code wild.c}'s {@code wild()}/{@code
 * wild1()}/{@code quick_wild()} (recursive, exponential -- fine for short random inputs). The
 * oracle corpus ({@code commands-listen.json}) checks a handful of cases end to end.
 */
class WildcardCaptureTest {

  @Test
  void capturesWhatEachWildcardMatched() {
    assertArrayEquals(new String[] {"a", "b", "cd"}, WildcardMatcher.capture("*?x*", "abxcd", 3));
    assertArrayEquals(new String[] {null, "aa"}, WildcardMatcher.capture("**x", "aax", 2));
    assertArrayEquals(
        new String[] {"a", null, "bc", "d"}, WildcardMatcher.capture("?**?", "abcd", 4));
    assertArrayEquals(new String[] {" world"}, WildcardMatcher.capture("HELLO*", "hello world", 1));
    assertArrayEquals(new String[] {"a"}, WildcardMatcher.capture("?*?", "abc", 1));
    assertArrayEquals(new String[2], WildcardMatcher.capture("abc", "ABC", 2));
    assertNull(WildcardMatcher.capture("a*", "bcd", 10));
  }

  @Test
  void matchesCsWild1OnRandomPatterns() {
    Random random = new Random(20261204);
    String patternChars = "ab*?";
    String subjectChars = "abA";
    for (int n = 0; n < 50_000; n++) {
      String pattern = randomString(random, patternChars, 1 + random.nextInt(8));
      String subject = randomString(random, subjectChars, random.nextInt(9));
      int nargs = random.nextInt(4) == 0 ? random.nextInt(3) : 10;
      String[] expected = new CWild(pattern, subject, nargs).wild();
      String[] actual = WildcardMatcher.capture(pattern, subject, nargs);
      String what = pattern + " / " + subject + " / " + nargs;
      if (expected == null) {
        assertNull(actual, what);
      } else {
        assertArrayEquals(expected, actual, what);
      }
      assertEquals(expected != null, WildcardMatcher.matches(pattern, subject), what);
    }
  }

  private static String randomString(Random random, String chars, int length) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < length; i++) {
      s.append(chars.charAt(random.nextInt(chars.length())));
    }
    return s.toString();
  }

  /** {@code wild.c}, statement by statement, over NUL-terminated arrays. */
  private static final class CWild {
    private final char[] t;
    private final char[] d;
    private final String[] args;
    private final int numargs;

    CWild(String pattern, String subject, int nargs) {
      t = (pattern + "\0").toCharArray();
      d = (subject + "\0").toCharArray();
      args = new String[nargs];
      numargs = nargs;
    }

    private static boolean equal(char a, char b) {
      return Character.toLowerCase(a) == Character.toLowerCase(b);
    }

    String[] wild() {
      int ti = 0;
      int di = 0;
      while (t[ti] != '*' && t[ti] != '?') {
        if (t[ti] == '\\') {
          ti++;
        }
        if (!equal(d[di], t[ti])) {
          return null;
        }
        if (d[di] == 0) {
          return args;
        }
        ti++;
        di++;
      }
      int i = 0;
      for (int scan = ti; t[scan] != 0 && i < numargs; scan++) {
        if (t[scan] == '?' || t[scan] == '*') {
          args[i++] = "";
        }
      }
      boolean value = numargs > 0 ? wild1(ti, di, 0) : quickWild(ti, di);
      if (!value) {
        return null;
      }
      for (i = 0; i < numargs; i++) {
        if (args[i] != null && args[i].isEmpty()) {
          args[i] = null;
        }
      }
      return args;
    }

    private boolean quickWild(int ti, int di) {
      while (t[ti] != '*') {
        switch (t[ti]) {
          case '?':
            if (d[di] == 0) {
              return false;
            }
            break;
          case '\\':
            ti++;
            // fall through
          default:
            if (!equal(d[di], t[ti])) {
              return false;
            }
            if (d[di] == 0) {
              return true;
            }
        }
        ti++;
        di++;
      }
      ti++;
      if (t[ti] == 0) {
        return true;
      }
      while (t[ti] == '?' || t[ti] == '*') {
        if (t[ti] == '?') {
          if (d[di] == 0) {
            return false;
          }
          di++;
        }
        ti++;
      }
      if (t[ti] == '\\') {
        ti++;
      }
      if (t[ti] == 0) {
        return true;
      }
      while (d[di] != 0) {
        if (equal(d[di], t[ti]) && quickWild(ti + 1, di + 1)) {
          return true;
        }
        di++;
      }
      return false;
    }

    private boolean wild1(int ti, int di, int arg) {
      while (t[ti] != '*') {
        switch (t[ti]) {
          case '?':
            if (d[di] == 0) {
              return false;
            }
            args[arg] = String.valueOf(d[di]);
            arg++;
            if (arg >= numargs) {
              return quickWild(ti + 1, di + 1);
            }
            break;
          case '\\':
            ti++;
            // fall through
          default:
            if (!equal(d[di], t[ti])) {
              return false;
            }
            if (d[di] == 0) {
              return true;
            }
        }
        ti++;
        di++;
      }
      if (t[ti + 1] == 0) {
        args[arg] = text(di, end(di));
        return true;
      }
      int datapos = di;
      int argpos = arg;
      int numextra;
      do {
        if (argpos < arg) {
          args[argpos] = "";
          argpos++;
          if (argpos >= numargs) {
            return quickWild(ti, di);
          }
          while (argpos < arg) {
            args[argpos] = String.valueOf(d[datapos]);
            datapos++;
            argpos++;
            if (argpos >= numargs) {
              return quickWild(ti, di);
            }
          }
        }
        ti++;
        arg++;
        numextra = 0;
        while (t[ti] == '?') {
          if (d[di] == 0) {
            return false;
          }
          ti++;
          di++;
          arg++;
          numextra++;
        }
      } while (t[ti] == '*');
      if (t[ti] == '\\') {
        ti++;
      }
      while (true) {
        if (t[ti] != 0) {
          while (!equal(d[di], t[ti])) {
            if (d[di] == 0) {
              return false;
            }
            di++;
          }
        } else {
          while (d[di] != 0) {
            di++;
          }
        }
        if (d[di] == 0
            || (arg < numargs ? wild1(ti + 1, di + 1, arg) : quickWild(ti + 1, di + 1))) {
          args[argpos] = text(datapos, di - numextra);
          datapos = di - numextra;
          argpos++;
          while (numextra > 0) {
            if (argpos >= numargs) {
              return true;
            }
            args[argpos] = String.valueOf(d[datapos]);
            datapos++;
            argpos++;
            numextra--;
          }
          return true;
        }
        di++;
      }
    }

    private int end(int from) {
      int i = from;
      while (d[i] != 0) {
        i++;
      }
      return i;
    }

    private String text(int from, int to) {
      return new String(d, from, to - from);
    }
  }
}
