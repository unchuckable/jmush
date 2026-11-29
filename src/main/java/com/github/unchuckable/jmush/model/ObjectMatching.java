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
    String digits = string.substring(1);
    for (int i = 0; i < digits.length(); i++) {
      if (digits.charAt(i) < '0' || digits.charAt(i) > '9') {
        return null;
      }
    }
    try {
      DbRef ref = DbRef.of(Integer.parseInt(digits));
      return db.isGood(ref) ? db.get(ref) : null;
    } catch (NumberFormatException e) {
      return null;
    }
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

  /** {@code munge_space_for_match}: trims and collapses whitespace runs to single spaces. */
  static String mungeSpace(String name) {
    return String.join(" ", name.strip().split("\\s+"));
  }
}
