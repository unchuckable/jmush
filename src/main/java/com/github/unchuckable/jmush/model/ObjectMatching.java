package com.github.unchuckable.jmush.model;

import java.util.Locale;

/**
 * The slice of {@code match.c} that works without locations: resolving a name to an object for
 * {@code player}, as {@code init_match} + {@code match_everything} + {@code match_result} do
 * (quietly -- callers that want C's "I don't see that here." do their own reporting).
 *
 * <p>Modeled: {@code me}, an absolute {@code #<digits>} dbref of a good object ({@code
 * absolute_name}/{@code parse_dbref}), and {@code *<player name>} ({@code lookup_player},
 * case-insensitive). <b>Not modeled yet</b> (need locations and contents): {@code here}, exits,
 * neighbors and possessions by name, and {@code lookup_player}'s fallback to connected-player name
 * prefixes -- those all just don't match.
 */
public final class ObjectMatching {

  private ObjectMatching() {
    // static helpers, do not instantiate
  }

  /** The matched object, or {@code null} for no (or an ambiguous) match. */
  public static MushObject match(Database db, MushObject player, String name) {
    String string = mungeSpace(name);
    MushObject absolute = absolute(db, string);
    if (absolute != null && absolute == player) {
      return player;
    }
    if (string.toLowerCase(Locale.ROOT).equals("me")) {
      return player;
    }
    if (absolute != null) {
      return absolute;
    }
    if (string.startsWith("*")) {
      return lookupPlayer(db, string.substring(1).strip());
    }
    return null;
  }

  /** {@code absolute_name(1)}: {@code #} plus all digits, naming a good object. */
  private static MushObject absolute(Database db, String string) {
    if (string.length() < 2 || string.charAt(0) != '#') {
      return null;
    }
    long number = 0;
    for (int i = 1; i < string.length(); i++) {
      char c = string.charAt(i);
      if (c < '0' || c > '9') {
        return null;
      }
      number = number * 10 + (c - '0');
      if (number > Integer.MAX_VALUE) {
        return null; // what Integer.parseInt rejected
      }
    }
    DbRef ref = DbRef.of((int) number);
    return db.isGood(ref) ? db.get(ref) : null;
  }

  /**
   * {@code lookup_player(NOTHING, name, ...)}: {@code #<number>} naming a player, else a player
   * whose name matches case-insensitively.
   */
  private static MushObject lookupPlayer(Database db, String name) {
    if (name.startsWith("#")) {
      MushObject object = absolute(db, name);
      return object != null && object.getType() == ObjectType.PLAYER ? object : null;
    }
    for (MushObject object : db.objects()) {
      if (object.getType() == ObjectType.PLAYER
          && object.getName() != null
          && object.getName().equalsIgnoreCase(name)) {
        return object;
      }
    }
    return null;
  }

  /**
   * {@code munge_space_for_match}: trims and collapses whitespace runs to single spaces. Runs on
   * every object lookup ({@code u()}, {@code get()}, ...), so it's a scan that returns {@code name}
   * itself when there's nothing to change -- the usual case -- rather than a regex split. Exactly
   * the former {@code String.join(" ", name.strip().split("\\s+"))}: {@link String#strip} trims
   * {@link Character#isWhitespace} characters, then runs of {@code \s} (ASCII 9-13 and space)
   * collapse.
   */
  static String mungeSpace(String name) {
    int start = 0;
    int end = name.length();
    while (start < end && Character.isWhitespace(name.charAt(start))) {
      start++;
    }
    while (end > start && Character.isWhitespace(name.charAt(end - 1))) {
      end--;
    }
    boolean clean = start == 0 && end == name.length();
    for (int i = start; clean && i < end; i++) {
      char c = name.charAt(i);
      if (isRegexSpace(c) && (c != ' ' || isRegexSpace(name.charAt(i + 1)))) {
        clean = false;
      }
    }
    if (clean) {
      return name;
    }
    StringBuilder result = new StringBuilder(end - start);
    for (int i = start; i < end; i++) {
      char c = name.charAt(i);
      if (isRegexSpace(c)) {
        while (i + 1 < end && isRegexSpace(name.charAt(i + 1))) {
          i++;
        }
        result.append(' ');
      } else {
        result.append(c);
      }
    }
    return result.toString();
  }

  private static boolean isRegexSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }
}
