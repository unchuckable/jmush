package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;

/**
 * {@code predicates.c}'s name and password rules: {@code ok_name}, {@code ok_player_name} and
 * {@code ok_password}.
 */
public final class ObjectNames {

  private static final char ESC = '\033';

  /** {@code PLAYER_NAME_LIMIT}: a player name is shorter than this. */
  public static final int PLAYER_NAME_LIMIT = 22;

  private ObjectNames() {
    // static helpers, do not instantiate
  }

  /**
   * {@code ok_name}: something left once ANSI codes are stripped, printable (ESC allowed), no
   * leading or trailing space, not starting with {@code *}, {@code #} or {@code !}, no {@code =},
   * {@code &} or {@code |}, and not {@code me}, {@code home} or {@code here}.
   */
  public static boolean okName(TextRules text, String name) {
    if (ansiOnly(name) || CLocale.isSpace(name.charAt(0))) {
      return false;
    }
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if ((c < ' ' || c > '~') && c != ESC) {
        return false;
      }
    }
    if (CLocale.isSpace(name.charAt(name.length() - 1))) {
      return false;
    }
    char first = name.charAt(0);
    if (first == '*' || first == '#' || first == '!') {
      return false;
    }
    if (name.indexOf('=') >= 0 || name.indexOf('&') >= 0 || name.indexOf('|') >= 0) {
      return false;
    }
    return !NameMatching.stringCompare(text, name, "me")
        && !NameMatching.stringCompare(text, name, "home")
        && !NameMatching.stringCompare(text, name, "here");
  }

  /**
   * {@code ok_player_name}: an {@link #okName ok name} shorter than {@link #PLAYER_NAME_LIMIT},
   * made of letters, digits and {@code `$_-.,'} (and spaces with {@code player_name_spaces}).
   */
  public static boolean okPlayerName(TextRules text, String name, boolean nameSpaces) {
    // C also tests for a leading space first, which okName repeats (and okName refuses "")
    if (!okName(text, name) || name.length() >= PLAYER_NAME_LIMIT) {
      return false;
    }
    String good = nameSpaces ? " `$_-.,'" : "`$_-.,'";
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      // C also refuses ESC here, which no good character is
      if (!CLocale.isAlnum(c) && good.indexOf(c) < 0) {
        return false;
      }
    }
    return true;
  }

  /**
   * {@code ok_password}: what's wrong with {@code password} (C's message), or {@code null} if it
   * will do. {@code safer} ({@code safer_passwords}) asks for both cases and something else.
   */
  public static String passwordProblem(String password, boolean safer) {
    if (password.isEmpty()) {
      return "Null passwords are not allowed.";
    }
    boolean upper = false;
    boolean lower = false;
    boolean special = false;
    for (int i = 0; i < password.length(); i++) {
      char c = password.charAt(i);
      if (c < '!' || c > '~') {
        return "Illegal character in password.";
      }
      if (c >= 'A' && c <= 'Z') {
        upper = true;
      } else if (c >= 'a' && c <= 'z') {
        lower = true;
      } else if (c != '\'' && c != '-') {
        special = true;
      }
    }
    if (looksEncrypted(password)) {
      return "Please choose another password.";
    }
    if (safer && !upper) {
      return "The password must contain at least one capital letter.";
    }
    if (safer && !lower) {
      return "The password must contain at least one lowercase letter.";
    }
    if (safer && !special) {
      return "The password must contain at least one number or a symbol other than the apostrophe or"
          + " dash.";
    }
    return null;
  }

  /** Whether {@code password} has the shape of {@code crypt(..., "XX")}'s output. */
  static boolean looksEncrypted(String password) {
    return password.length() == 13 && password.charAt(0) == 'X' && password.charAt(1) == 'X';
  }

  /**
   * Whether {@code strip_ansi(name)} is empty: {@code log.c}'s {@code strip_ansi} drops each ESC
   * and everything up to and including the next ASCII letter (C-locale {@code isalpha}). That's
   * {@code mushcode.Ansi.strip}'s rule, restated here because {@code model} doesn't depend on
   * {@code mushcode}.
   */
  private static boolean ansiOnly(String name) {
    int i = 0;
    while (i < name.length()) {
      if (name.charAt(i) != ESC) {
        return false;
      }
      while (i < name.length() && !CLocale.isAlpha(name.charAt(i))) {
        i++;
      }
      if (i < name.length()) {
        i++;
      }
    }
    return true;
  }

  /** An exit's displayed name: its name up to the first {@code ;} (the rest are aliases). */
  public static String firstName(String name) {
    int semicolon = name.indexOf(';');
    return semicolon < 0 ? name : name.substring(0, semicolon);
  }

  /** {@code Name(#n)}, as C's messages name an object. */
  public static String withDbRef(MushObject x) {
    return x.getName() + "(#" + x.getDbRef().number() + ")";
  }
}
