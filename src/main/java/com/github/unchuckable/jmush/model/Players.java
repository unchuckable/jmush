package com.github.unchuckable.jmush.model;

import java.time.Instant;
import java.util.function.Consumer;
import org.apache.commons.codec.digest.UnixCrypt;

/**
 * {@code player.c}'s players: {@code create_player} (with {@code create_obj}'s player part), {@code
 * check_pass}, and {@code db_make_minimal}'s starting database.
 */
public final class Players {

  /** {@code crypt}'s salt for passwords: C stores {@code crypt(password, "XX")}. */
  private static final String SALT = "XX";

  /** {@code db_make_minimal}'s password for {@code Wizard} (#1). */
  public static final String MINIMAL_GOD_PASSWORD = "potrzebie";

  private Players() {
    // static helpers, do not instantiate
  }

  /**
   * {@code check_pass}: no password set, or {@code password} matches the stored one (plain, as old
   * databases have it, or {@code crypt}ed); never the encrypted form typed in.
   */
  public static boolean checkPassword(MushObject player, String password) {
    AttributeValue stored = player.getAttribute(BuiltinAttributes.PASS);
    String target = stored == null ? "" : stored.text();
    if (!target.isEmpty()
        && !target.equals(password)
        && !UnixCrypt.crypt(password, SALT).equals(target)) {
      return false;
    }
    return !ObjectNames.looksEncrypted(password);
  }

  /** Stores {@code password} the way {@code s_Pass(player, crypt(password, "XX"))} does. */
  public static void setPassword(MushObject player, String password) {
    player.setAttribute(BuiltinAttributes.PASS, UnixCrypt.crypt(password, SALT));
  }

  /**
   * {@code create_player(name, password, creator, 0, isguest)}: a new player at the top of the
   * database, its own owner, homed at {@code start_home()}, not placed anywhere (the caller moves
   * it). Refusals go to {@code complaints} with C's messages ({@code creator} {@code NOTHING} in C
   * sends them nowhere -- pass a no-op); {@code null} then.
   *
   * <p>Not yet: {@code player_flags}, {@code player_parent}, bad-name lists, money and quotas
   * beyond the {@code Quota}/{@code RQuota} text, the free list.
   */
  public static MushObject create(
      Database db, String name, String password, boolean guest, Consumer<String> complaints) {
    String pass = trimSpaces(password);
    if (!guest) {
      String problem = ObjectNames.passwordProblem(pass);
      if (problem != null) {
        complaints.accept(problem);
        return null;
      }
    }
    String clean = ObjectMatching.mungeSpace(name);
    // as C: an empty name skips ok_player_name (and an empty name matches no player)
    if (!clean.isEmpty()
        && !ObjectNames.okPlayerName(db.text(), clean, db.config().playerNameSpaces())) {
      complaints.accept("That's a silly name for a player!");
      return null;
    }
    if (ObjectMatching.lookupPlayer(db, null, clean, false) != null) {
      complaints.accept("The name " + name + " is already taken.");
      return null;
    }
    MushObject player =
        new MushObject().setDbRef(DbRef.of(db.top())).setType(ObjectType.PLAYER).setName(clean);
    player.setOwner(player.getDbRef());
    db.add(player);
    Instant now = db.clock().instant();
    player.setAttribute(BuiltinAttributes.LAST, CTime.ctime(now, db.clock().getZone()));
    String quota = "20 20 20 20 20";
    player.setAttribute(BuiltinAttributes.QUOTA, quota);
    player.setAttribute(BuiltinAttributes.RQUOTA, quota);
    setPassword(player, pass);
    player.setLink(startHome(db));
    return player;
  }

  /** {@code start_home()}: {@code player_starting_home}, else {@code player_starting_room}. */
  public static DbRef startHome(Database db) {
    int home = db.config().playerStartingHome();
    return DbRef.of(home != DbRef.NOTHING.number() ? home : db.config().playerStartingRoom());
  }

  /** {@code player_starting_room}. */
  public static DbRef startRoom(Database db) {
    return DbRef.of(db.config().playerStartingRoom());
  }

  /**
   * {@code db_make_minimal}: an empty {@code db} becomes Limbo (#0, a room owned by #1) and Wizard
   * (#1, WIZARD, password {@code potrzebie}) inside it.
   */
  public static void makeMinimal(Database db) {
    MushObject limbo =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setType(ObjectType.ROOM)
            .setName("Limbo")
            .setOwner(Database.GOD);
    db.add(limbo);
    MushObject god = create(db, "Wizard", MINIMAL_GOD_PASSWORD, true, message -> {});
    if (god == null || !god.getDbRef().equals(Database.GOD)) {
      throw new IllegalStateException("db_make_minimal: Wizard isn't #1");
    }
    god.addFlag(Flag.WIZARD);
    god.setLocation(limbo.getDbRef());
    god.setNext(DbRef.NOTHING);
    limbo.setContents(god.getDbRef());
    god.setLink(limbo.getDbRef());
  }

  /** {@code trim_spaces}: no leading or trailing whitespace, inner runs one space. */
  static String trimSpaces(String s) {
    StringBuilder out = new StringBuilder(s.length());
    int p = 0;
    int n = s.length();
    while (p < n && CLocale.isSpace(s.charAt(p))) {
      p++;
    }
    while (p < n) {
      while (p < n && !CLocale.isSpace(s.charAt(p))) {
        out.append(s.charAt(p++));
      }
      while (p < n && CLocale.isSpace(s.charAt(p))) {
        p++;
      }
      if (p < n) {
        out.append(' ');
      }
    }
    return out.toString();
  }
}
