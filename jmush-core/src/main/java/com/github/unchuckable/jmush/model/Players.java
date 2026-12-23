package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.config.MushConfig;
import java.time.Instant;
import java.util.function.BooleanSupplier;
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
   */
  public static MushObject create(
      Database db, String name, String password, boolean guest, Consumer<String> complaints) {
    return create(db, name, password, guest, null, null, complaints);
  }

  /**
   * {@code badname_check}: whether {@code name} matches none of the configured {@code bad_name}
   * wildcard patterns.
   */
  public static boolean badNameCheck(Database db, String name) {
    for (String pattern : db.config().badNames()) {
      if (WildcardMatcher.matches(pattern, name)) {
        return false;
      }
    }
    return true;
  }

  /**
   * {@code create_player(name, password, creator, isrobot, isguest)}: as {@link #create(Database,
   * String, String, boolean, Consumer)}, or -- for a non-null {@code robotOwner} -- {@code
   * create_obj}'s robot: owned by {@code robotOwner}, no pennies, the ROBOT flag. {@code
   * creatorPays}, when there is a creator (C's {@code creator} isn't {@code NOTHING}), is asked
   * after the name checks: a robot's {@code Inherits} check and {@code canpayfees}/{@code payfees}
   * -- {@code robot_cost} and {@code player_quota} for a robot, nothing and {@code starting_quota}
   * for a player; it tells why not itself. A new player's quotas start at {@code starting_quota}
   * and the typed {@code starting_*_quota}s (a robot's total at {@code player_quota}); a player
   * (not a robot) then pays its own {@code player_quota}.
   */
  public static MushObject create(
      Database db,
      String name,
      String password,
      boolean guest,
      MushObject robotOwner,
      BooleanSupplier creatorPays,
      Consumer<String> complaints) {
    String pass = CLocale.compressSpaces(password); // C's trim_spaces
    if (!guest) {
      String problem = ObjectNames.passwordProblem(pass, db.config().saferPasswords());
      if (problem != null) {
        complaints.accept(problem);
        return null;
      }
    }
    String clean = CLocale.compressSpaces(name);
    if (!badNameCheck(db, clean)) {
      complaints.accept("That name is not allowed.");
      return null;
    }
    // as C: an empty name skips ok_player_name (and an empty name matches no player)
    if (!clean.isEmpty()
        && !ObjectNames.okPlayerName(db.text(), clean, db.config().playerNameSpaces())) {
      complaints.accept(
          "That's a silly name for " + (robotOwner == null ? "a player!" : "a robot!"));
      return null;
    }
    if (ObjectMatching.lookupPlayer(db, null, clean, false) != null) {
      complaints.accept("The name " + name + " is already taken.");
      return null;
    }
    if (creatorPays != null && !creatorPays.getAsBoolean()) {
      return null;
    }
    MushObject player =
        new MushObject()
            .setDbRef(db.newObjectRef())
            .setType(ObjectType.PLAYER)
            .setName(clean)
            .setParent(db.defaultParent(ObjectType.PLAYER));
    if (robotOwner == null) {
      player.setOwner(player.getDbRef());
      player.setPennies(db.config().startingMoney());
      player.setFlags(db.defaultFlags(DefaultFlags.PLAYER));
    } else {
      player.setOwner(robotOwner.getDbRef());
      player.setFlags(db.defaultFlags(DefaultFlags.ROBOT));
    }
    db.add(player);
    Instant now = db.clock().instant();
    player.setAttribute(BuiltinAttributes.LAST, CTime.ctime(now, db.clock().getZone()));
    MushConfig config = db.config();
    String quota =
        Quotas.format(
            robotOwner == null ? config.startingQuota() : config.playerQuota(),
            config.startingRoomQuota(),
            config.startingExitQuota(),
            config.startingThingQuota(),
            config.startingPlayerQuota());
    player.setAttribute(BuiltinAttributes.QUOTA, quota);
    player.setAttribute(BuiltinAttributes.RQUOTA, quota);
    if (robotOwner == null) {
      Money.payFees(db, player, 0, config.playerQuota(), ObjectType.PLAYER);
    }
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
            .setOwner(Database.GOD)
            .setPennies(1);
    db.add(limbo);
    MushObject god = create(db, "Wizard", MINIMAL_GOD_PASSWORD, true, message -> {});
    if (god == null || !god.getDbRef().equals(Database.GOD)) {
      throw new IllegalStateException("db_make_minimal: Wizard isn't #1");
    }
    god.addFlag(Flag.WIZARD);
    god.setPennies(1000);
    god.setLocation(limbo.getDbRef());
    god.setNext(DbRef.NOTHING);
    limbo.setContents(god.getDbRef());
    god.setLink(limbo.getDbRef());
  }
}
