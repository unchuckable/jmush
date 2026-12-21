package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * {@code match.c}: resolving a name to an object as seen by {@code player}. An instance is C's
 * match state ({@code md}): {@link #init} it with the name, run the {@code match_*} steps wanted --
 * usually {@link #matchEverything} -- and read {@link #result()}. Each step offers candidates with
 * a confidence ({@code CON_*} bits: dbref beats token beats complete name beats a word prefix, and
 * being nearby or of the preferred type adds to it); the most confident wins, and several equally
 * confident ones make the result ambiguous ({@link #isAmbiguous}).
 *
 * <p>The steps: {@code me}; {@code here} (also the location's full name); an absolute {@code #n};
 * {@code *player} (exact name, else a unique prefix of a connected player's, never a DARK one);
 * then, unless one of those was a token or dbref, exits of the player itself and of its location
 * (each walking parents, {@code ;}-separated names matched whole, darkness not checked), then the
 * contents of its location and its own (full name, else a word prefix).
 *
 * <p><b>Deliberate divergence:</b> C picks randomly between equally confident candidates ({@code
 * random() % 2}). That only shows when {@code no_ambiguous_match} is on or the caller ignores
 * ambiguity ({@link #lastResult()}); jmush deterministically keeps the last one offered, which is
 * what {@code no_ambiguous_match}'s help text promises. Lock checks ({@code
 * init_match_check_keys}) are {@link #initCheckKeys}. Not modeled yet: player aliases ({@code
 * @alias}) in {@code *player} lookups (see {@link Database#playerIndexChanged}).
 */
public final class ObjectMatching {

  /** {@code match_everything}'s {@code MAT_*} key bits. */
  public enum Option {
    /** {@code MAT_NO_EXITS}: don't check for exits. */
    NO_EXITS,
    /** {@code MAT_EXIT_PARENTS}: check for exits in parents. */
    EXIT_PARENTS,
    /** {@code MAT_NUMERIC}: check for un-#ified dbrefs. */
    NUMERIC,
    /** {@code MAT_HOME}: check for {@code home}. */
    HOME
  }

  /** {@code MAT_EXIT_PARENTS} alone, the key nearly every lookup uses ({@code match_thing}). */
  public static final Set<Option> EXIT_PARENTS =
      Collections.unmodifiableSet(EnumSet.of(Option.EXIT_PARENTS));

  /** No options: {@code match_everything(0)}. */
  public static final Set<Option> NO_OPTIONS =
      Collections.unmodifiableSet(EnumSet.noneOf(Option.class));

  private static final int CON_LOCAL = 0x01;
  private static final int CON_TYPE = 0x02;
  private static final int CON_LOCK = 0x04;
  private static final int CON_COMPLETE = 0x08;
  private static final int CON_TOKEN = 0x10;
  private static final int CON_DBREF = 0x20;

  private final Perspective pv;
  private final Database db;
  private final MushObject player;
  private final String string;
  private final ObjectType preferredType;
  private final MushObject absoluteForm;
  private boolean checkKeys;
  private int confidence = -1;
  private int count;
  private MushObject match;
  private boolean matchIsHome;

  private ObjectMatching(Perspective pv, MushObject player, String name, ObjectType preferredType) {
    this.pv = pv;
    this.db = pv.database();
    this.player = player;
    this.string = CLocale.compressSpaces(name);
    this.preferredType = preferredType;
    this.absoluteForm = absolute(this.db, string);
  }

  /** Who is looking: whose perspective the match takes, and who is told about a failure. */
  public MushObject player() {
    return player;
  }

  /** {@code init_match(player, name, type)}; {@code preferredType} may be {@code null} (NOTYPE). */
  public static ObjectMatching init(
      Perspective pv, MushObject player, String name, ObjectType preferredType) {
    return new ObjectMatching(pv, player, name, preferredType);
  }

  /**
   * {@code init_match_check_keys}: {@link #init}, and candidates the player passes the default lock
   * of are more confident -- {@code locate()}'s {@code L}.
   */
  public static ObjectMatching initCheckKeys(
      Perspective pv, MushObject player, String name, ObjectType preferredType) {
    ObjectMatching md = new ObjectMatching(pv, player, name, preferredType);
    md.checkKeys = true;
    return md;
  }

  /**
   * The outcome of {@code match_everything(MAT_EXIT_PARENTS)} for the two forms that decide it
   * without the match state, else {@code null}: a good {@code #n} wins outright (every later step
   * stops at dbref confidence), and so does {@code me} (a token no other step can reach for it).
   * Object lookups ({@code u()}, {@code get()}, ...) mostly take one of these forms, so this saves
   * them the state.
   */
  public static MushObject shortcut(Database db, MushObject player, String name) {
    return shortcut(db, player, name, 0, name.length());
  }

  /**
   * {@link #shortcut} on {@code name.substring(from, to)}, without making that substring -- for the
   * object part of an {@code obj/attr} reference. Trimming the range is all {@code
   * munge_space_for_match} can change for the two forms decided here (neither has inner spaces).
   */
  public static MushObject shortcut(Database db, MushObject player, String name, int from, int to) {
    from = CLocale.skipSpace(name, from, to);
    while (to > from && CLocale.isSpace(name.charAt(to - 1))) {
      to--;
    }
    if (to - from >= 2 && name.charAt(from) == '#') {
      return parseDbref(db, name, from + 1, to);
    }
    if (to - from == 2 && CLocale.regionMatchesIgnoreCase(name, from, "me", 0, 2)) {
      return player;
    }
    return null;
  }

  /**
   * {@code match_thing}'s lookup -- {@code match_everything(MAT_EXIT_PARENTS)} and {@code
   * match_result} -- quietly: the object, or {@code null} for no match or an ambiguous one (what
   * {@code parse_thing_slash}'s {@code Good_obj} check makes of it). Callers that report failures
   * ({@code match_status}) use {@link #shortcut} and an instance, which tells the two apart.
   */
  public static MushObject match(Perspective pv, MushObject player, String name) {
    MushObject quick = shortcut(pv.database(), player, name);
    if (quick != null) {
      return quick;
    }
    ObjectMatching md = new ObjectMatching(pv, player, name, null);
    md.matchEverything(EXIT_PARENTS);
    MushObject found = md.result();
    return MushObject.isGood(found) ? found : null;
  }

  private void promote(MushObject what, int conf) {
    if (preferredType != null && MushObject.isGood(what) && what.getType() == preferredType) {
      conf |= CON_TYPE;
    }
    if (checkKeys
        && MushObject.isGood(what)
        && pv.couldDoit(player, what, BuiltinAttributes.LOCK)) {
      conf |= CON_LOCK;
    }
    offer(what, false, conf);
  }

  /** {@code promote_match}'s bookkeeping; {@code home} stands for C's {@code HOME} token. */
  private void offer(MushObject what, boolean home, int conf) {
    if (count == 0 || conf > confidence) {
      confidence = conf;
      count = 1;
    } else if (conf == confidence) {
      count++; // C keeps one of the tied candidates at random; see the class javadoc
    } else {
      return;
    }
    match = what;
    matchIsHome = home;
  }

  /** {@code match_player}: a player by absolute dbref, or {@code *name}. */
  public void matchPlayer() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (absoluteForm != null && absoluteForm.getType() == ObjectType.PLAYER) {
      promote(absoluteForm, CON_DBREF);
      return;
    }
    if (!string.isEmpty() && string.charAt(0) == '*') {
      int p = CLocale.skipSpace(string, 1);
      MushObject found = lookupPlayer(string.substring(p));
      if (MushObject.isGood(found)) {
        promote(found, CON_TOKEN);
      }
    }
  }

  /** {@code match_absolute}: {@code #n} naming a good object. */
  public void matchAbsolute() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (absoluteForm != null) {
      promote(absoluteForm, CON_DBREF);
    }
  }

  /** {@code match_numeric}: a bare number naming a good object. */
  public void matchNumeric() {
    if (confidence >= CON_DBREF) {
      return;
    }
    MushObject found = parseDbref(db, string, 0, string.length());
    if (found != null) {
      promote(found, CON_DBREF);
    }
  }

  /** {@code match_me}: the player by dbref, or {@code me}. */
  public void matchMe() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (absoluteForm != null && absoluteForm == player) {
      promote(player, CON_DBREF | CON_LOCAL);
      return;
    }
    if (NameMatching.stringCompare(db.text(), string, "me")) {
      promote(player, CON_TOKEN | CON_LOCAL);
    }
  }

  /** {@code match_home}: {@code home} (see {@link #matchedHome}). */
  public void matchHome() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (NameMatching.stringCompare(db.text(), string, "home")) {
      offer(null, true, CON_TOKEN);
    }
  }

  /** {@code match_here}: the player's location by dbref, {@code here}, or its full name. */
  public void matchHere() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      if (MushObject.isGood(loc)) {
        if (loc == absoluteForm) {
          promote(loc, CON_DBREF | CON_LOCAL);
        } else if (NameMatching.stringCompare(db.text(), string, "here")) {
          promote(loc, CON_TOKEN | CON_LOCAL);
        } else if (NameMatching.stringCompare(db.text(), string, loc.getName())) {
          promote(loc, CON_COMPLETE | CON_LOCAL);
        }
      }
    }
  }

  /** {@code match_list}: a member of the list from {@code first} by dbref, full name, or prefix. */
  private void matchList(DbRef first, int local) {
    if (confidence >= CON_DBREF) {
      return;
    }
    // C's DOLIST in place (see Locations.list), not a list copy: this runs on every name lookup
    DbRef current = first;
    for (int steps = 0; !current.equals(DbRef.NOTHING) && steps <= db.size(); steps++) {
      MushObject member = db.get(current);
      if (member == null || member.getNext().equals(current)) {
        break;
      }
      current = member.getNext();
      if (member == absoluteForm) {
        promote(member, CON_DBREF | local);
        return;
      }
      String name = member.getName();
      if (NameMatching.stringCompare(db.text(), name, string)) {
        promote(member, CON_COMPLETE | local);
      } else if (NameMatching.stringMatch(db.text(), name, string)) {
        promote(member, local);
      }
    }
  }

  /** {@code match_possession}: something the player carries. */
  public void matchPossession() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasContents()) {
      matchList(player.getContents(), CON_LOCAL);
    }
  }

  /** {@code match_neighbor}: something in the player's location. */
  public void matchNeighbor() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      if (MushObject.isGood(loc)) {
        matchList(loc.getContents(), CON_LOCAL);
      }
    }
  }

  /**
   * {@code match_exit_internal}: an exit of {@code loc} by dbref (if visible: {@code exit_visible},
   * with {@code baseloc}'s darkness) or by one of its {@code ;}-names. True if something matched --
   * or {@code loc} can't have exits, which also ends a parent walk.
   */
  private boolean matchExitInternal(MushObject loc, MushObject baseloc, int local) {
    if (!MushObject.isGood(loc) || !loc.getType().hasExits()) {
      return true;
    }
    boolean result = false;
    DbRef current = loc.getExits();
    for (int steps = 0; !current.equals(DbRef.NOTHING) && steps <= db.size(); steps++) {
      MushObject exit = db.get(current);
      if (exit == null || exit.getNext().equals(current)) {
        break;
      }
      current = exit.getNext();
      if (exit == absoluteForm) {
        if (AttributeAccess.exitVisible(
            pv, exit, player, AttributeAccess.exitKey(pv, player, loc, baseloc))) {
          promote(exit, CON_DBREF | local);
          return true;
        }
      }
      if (NameMatching.matchesExitFromList(db.text(), string, exit.getName())) {
        promote(exit, CON_COMPLETE | local);
        result = true;
      }
    }
    return result;
  }

  /** {@code match_exit}: an exit of the player's location. */
  public void matchExit() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      matchExitInternal(loc, loc, CON_LOCAL);
    }
  }

  /** {@code match_exit_with_parents}: an exit of the player's location or its parents. */
  public void matchExitWithParents() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      walkParentExits(loc);
    }
  }

  /**
   * {@code match_master_exit}: an exit of the {@code master_room} (for players that have exits).
   */
  public void matchMasterExit() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasExits()) {
      MushObject master = db.get(db.config().masterRoom());
      matchExitInternal(master, master, 0);
    }
  }

  /**
   * {@code match_zone_exit}: an exit of the player's own zone (C reads {@code Zone(player)}, though
   * its caller checks the location's zone).
   */
  public void matchZoneExit() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasExits()) {
      MushObject zone = db.get(player.getZone());
      matchExitInternal(zone, zone, 0);
    }
  }

  /** {@code match_carried_exit}: an exit on the player itself. */
  public void matchCarriedExit() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player) && player.getType().hasExits()) {
      matchExitInternal(player, player, CON_LOCAL);
    }
  }

  /** {@code match_carried_exit_with_parents}: an exit on the player or its parents. */
  public void matchCarriedExitWithParents() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (MushObject.isGood(player)
        && (player.getType().hasExits() || player.getType() == ObjectType.ROOM)) {
      walkParentExits(player);
    }
  }

  /** {@code ITER_PARENTS} from {@code base}, until a level matches (or can't have exits). */
  private void walkParentExits(MushObject base) {
    MushObject parent = base;
    for (int level = 0;
        MushObject.isGood(parent) && level < db.config().parentRecursionLimit();
        level++, parent = db.get(parent.getParent())) {
      if (matchExitInternal(parent, base, CON_LOCAL)) {
        break;
      }
    }
  }

  /**
   * {@code match_everything(key)}: me, here, absolute, (numeric, home,) player; and unless that
   * found a token or dbref, exits ({@link Option#EXIT_PARENTS}: with parents), neighbors,
   * possessions.
   */
  public void matchEverything(Set<Option> key) {
    matchMe();
    matchHere();
    matchAbsolute();
    if (key.contains(Option.NUMERIC)) {
      matchNumeric();
    }
    if (key.contains(Option.HOME)) {
      matchHome();
    }
    matchPlayer();
    if (confidence >= CON_TOKEN) {
      return;
    }
    if (!key.contains(Option.NO_EXITS)) {
      if (key.contains(Option.EXIT_PARENTS)) {
        matchCarriedExitWithParents();
        matchExitWithParents();
      } else {
        matchCarriedExit();
        matchExit();
      }
    }
    matchNeighbor();
    matchPossession();
  }

  /**
   * {@code match_result}: the matched object; {@code null} for no match, for {@code home} ({@link
   * #matchedHome}), or for several equally confident ones ({@link #isAmbiguous}) -- unless {@code
   * no_ambiguous_match}, which takes the last of those.
   */
  public MushObject result() {
    return count > 1 && !db.config().noAmbiguousMatch() ? null : match;
  }

  /** Whether {@link #result()} failed on several candidates (C's {@code AMBIGUOUS}). */
  public boolean isAmbiguous() {
    return count > 1 && !db.config().noAmbiguousMatch();
  }

  /** Whether the match is the {@code home} token (C's {@code HOME}), which is no object. */
  public boolean matchedHome() {
    return matchIsHome && !isAmbiguous();
  }

  /** {@code last_match_result}: the match, ambiguity ignored ({@code null} for none or home). */
  public MushObject lastResult() {
    return match;
  }

  /** {@code absolute_name(1)}: {@code #} plus all digits ({@code parse_dbref}), a good object. */
  private static MushObject absolute(Database db, String string) {
    if (string.length() < 2 || string.charAt(0) != '#') {
      return null;
    }
    return parseDbref(db, string, 1, string.length());
  }

  /**
   * {@code parse_dbref} on {@code string[from, to)}, naming a good object: all digits, read by C's
   * {@code atoi}, so a huge number wraps ({@code #4294967297} is {@code #1}).
   */
  private static MushObject parseDbref(Database db, String string, int from, int to) {
    if (from >= to) {
      return null;
    }
    int number = CNumbers.parseDbref(string, from, to);
    MushObject object = number < 0 ? null : db.get(number);
    return MushObject.isGood(object) ? object : null;
  }

  /**
   * {@code lookup_player(NOTHING, name, 1)}: {@code #n} naming a player (C's {@code is_number} +
   * {@code atoi}), else the player of that exact name (case-insensitive; the database's index, C's
   * {@code player_htab}), else the one connected player whose name starts with it ({@code
   * find_connected_name}) -- unless that one is DARK ({@code Hidden}). With no doer, {@code me} is
   * no one.
   */
  private MushObject lookupPlayer(String name) {
    return lookupPlayer(db, null, name);
  }

  /**
   * {@code lookup_player(doer, name, 1)}: {@code me} is {@code doer}; {@code #n} names a player
   * (any object for God); else the player of that exact name (case-insensitive; C's {@code
   * player_htab}), else the one connected player whose name starts with it ({@code
   * find_connected_name}, which skips DARK players for a {@code doer} without See_Hidden) -- never
   * a DARK one. {@code doer} may be {@code null} (C's {@code NOTHING}).
   */
  public static MushObject lookupPlayer(Database db, MushObject doer, String name) {
    return lookupPlayer(db, doer, name, true);
  }

  /**
   * {@code lookup_player(doer, name, check_who)}: as {@link #lookupPlayer(Database, MushObject,
   * String)}, the connected-player prefix step only with {@code checkWho} (logging in and creating
   * players leave it out).
   */
  public static MushObject lookupPlayer(
      Database db, MushObject doer, String name, boolean checkWho) {
    if (NameMatching.stringCompare(db.text(), name, "me")) {
      return doer;
    }
    if (name.startsWith("#")) {
      if (!CNumbers.isNumber(name, 1, name.length())) {
        return null;
      }
      MushObject object = db.get(CNumbers.atoi(name, 1, name.length()));
      if (!MushObject.isGood(object)) {
        return null;
      }
      return object.getType() == ObjectType.PLAYER || (doer != null && AttributeAccess.isGod(doer))
          ? object
          : null;
    }
    MushObject named = db.playerByName(name);
    if (named != null) {
      return MushObject.isGood(named) ? named : null;
    }
    if (!checkWho) {
      return null;
    }
    ConnectedMatch connected = findConnected(db, doer, name);
    return connected.player() == null || connected.player().hasFlag(Flag.DARK)
        ? null
        : connected.player();
  }

  /** {@link #findConnected}'s result: the one player found, or none because several were. */
  public record ConnectedMatch(MushObject player, boolean ambiguous) {}

  /**
   * {@code find_connected_name}/{@code find_connected_ambiguous}: the one connected player whose
   * name starts with {@code name}, leaving out DARK ones for a {@code doer} without See_Hidden.
   */
  public static ConnectedMatch findConnected(Database db, MushObject doer, String name) {
    boolean skipHidden = doer != null && !AttributeAccess.seeHidden(db, doer);
    MushObject found = null;
    for (MushObject object : db.connectedPlayers()) {
      if (skipHidden && object.hasFlag(Flag.DARK)) {
        continue;
      }
      if (NameMatching.stringPrefix(db.text(), object.getName(), 0, name)) {
        if (found != null) {
          return new ConnectedMatch(null, true);
        }
        found = object;
      }
    }
    return new ConnectedMatch(found, false);
  }
}
