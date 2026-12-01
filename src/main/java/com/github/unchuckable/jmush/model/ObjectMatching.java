package com.github.unchuckable.jmush.model;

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
 * what {@code no_ambiguous_match}'s help text promises. Not modeled yet: player aliases
 * ({@code @alias}) in {@code *player} lookups, and lock checks ({@code init_match_check_keys}).
 */
public final class ObjectMatching {

  /** {@code MAT_NO_EXITS}: don't check for exits. */
  public static final int NO_EXITS = 1;

  /** {@code MAT_EXIT_PARENTS}: check for exits in parents. */
  public static final int EXIT_PARENTS = 2;

  /** {@code MAT_NUMERIC}: check for un-#ified dbrefs. */
  public static final int NUMERIC = 4;

  /** {@code MAT_HOME}: check for {@code home}. */
  public static final int HOME = 8;

  private static final int CON_LOCAL = 0x01;
  private static final int CON_TYPE = 0x02;
  private static final int CON_LOCK = 0x04;
  private static final int CON_COMPLETE = 0x08;
  private static final int CON_TOKEN = 0x10;
  private static final int CON_DBREF = 0x20;

  private final Database db;
  private final MushObject player;
  private final String string;
  private final ObjectType preferredType;
  private final MushObject absoluteForm;
  private LockCheck lockCheck;
  private int confidence = -1;
  private int count;
  private MushObject match;
  private boolean matchIsHome;

  private ObjectMatching(Database db, MushObject player, String name, ObjectType preferredType) {
    this.db = db;
    this.player = player;
    this.string = mungeSpace(name);
    this.preferredType = preferredType;
    this.absoluteForm = absolute(db, string);
  }

  /** {@code init_match(player, name, type)}; {@code preferredType} may be {@code null} (NOTYPE). */
  public static ObjectMatching init(
      Database db, MushObject player, String name, ObjectType preferredType) {
    return new ObjectMatching(db, player, name, preferredType);
  }

  /** Whether {@code player} passes {@code thing}'s default lock ({@code could_doit}). */
  @FunctionalInterface
  public interface LockCheck {
    boolean couldDoit(MushObject player, MushObject thing);
  }

  /**
   * {@code init_match_check_keys}: {@link #init}, and candidates the player passes the default lock
   * of are more confident -- {@code locate()}'s {@code L}. Evaluating locks runs softcode, so the
   * caller supplies it.
   */
  public static ObjectMatching initCheckKeys(
      Database db, MushObject player, String name, ObjectType preferredType, LockCheck locks) {
    ObjectMatching md = new ObjectMatching(db, player, name, preferredType);
    md.lockCheck = locks;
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
    while (from < to && CLocale.isSpace(name.charAt(from))) {
      from++;
    }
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
  public static MushObject match(Database db, MushObject player, String name) {
    MushObject quick = shortcut(db, player, name);
    if (quick != null) {
      return quick;
    }
    ObjectMatching md = new ObjectMatching(db, player, name, null);
    md.matchEverything(EXIT_PARENTS);
    MushObject found = md.result();
    return md.good(found) ? found : null;
  }

  private void promote(MushObject what, int conf) {
    if (preferredType != null && good(what) && what.getType() == preferredType) {
      conf |= CON_TYPE;
    }
    if (lockCheck != null && good(what) && lockCheck.couldDoit(player, what)) {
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

  private boolean good(MushObject x) {
    return x != null && x.getType().isGood();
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
      int p = 1;
      while (p < string.length() && CLocale.isSpace(string.charAt(p))) {
        p++;
      }
      MushObject found = lookupPlayer(string.substring(p));
      if (good(found)) {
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
    if (good(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      if (good(loc)) {
        if (loc == absoluteForm) {
          promote(loc, CON_DBREF | CON_LOCAL);
        } else if (NameMatching.stringCompare(db.text(), string, "here")) {
          promote(loc, CON_TOKEN | CON_LOCAL);
        } else if (NameMatching.stringCompare(db.text(), string, name(loc))) {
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
      String name = name(member);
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
    if (good(player) && player.getType().hasContents()) {
      matchList(player.getContents(), CON_LOCAL);
    }
  }

  /** {@code match_neighbor}: something in the player's location. */
  public void matchNeighbor() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (good(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      if (good(loc)) {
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
    if (!good(loc) || !loc.getType().hasExits()) {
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
        boolean visible =
            AttributeAccess.exitVisible(
                db,
                exit,
                player,
                AttributeAccess.examinable(db, player, loc),
                AttributeAccess.isDark(db, loc),
                AttributeAccess.isDark(db, baseloc));
        if (visible) {
          promote(exit, CON_DBREF | local);
          return true;
        }
      }
      if (NameMatching.matchesExitFromList(db.text(), string, name(exit))) {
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
    if (good(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      matchExitInternal(loc, loc, CON_LOCAL);
    }
  }

  /** {@code match_exit_with_parents}: an exit of the player's location or its parents. */
  public void matchExitWithParents() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (good(player) && player.getType().hasLocation()) {
      MushObject loc = db.get(player.getLocation());
      walkParentExits(loc);
    }
  }

  /** {@code match_carried_exit}: an exit on the player itself. */
  public void matchCarriedExit() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (good(player) && player.getType().hasExits()) {
      matchExitInternal(player, player, CON_LOCAL);
    }
  }

  /** {@code match_carried_exit_with_parents}: an exit on the player or its parents. */
  public void matchCarriedExitWithParents() {
    if (confidence >= CON_DBREF) {
      return;
    }
    if (good(player) && (player.getType().hasExits() || player.getType() == ObjectType.ROOM)) {
      walkParentExits(player);
    }
  }

  /** {@code ITER_PARENTS} from {@code base}, until a level matches (or can't have exits). */
  private void walkParentExits(MushObject base) {
    MushObject parent = base;
    for (int level = 0;
        good(parent) && level < db.config().parentRecursionLimit();
        level++, parent = db.get(parent.getParent())) {
      if (matchExitInternal(parent, base, CON_LOCAL)) {
        break;
      }
    }
  }

  /**
   * {@code match_everything(key)}: me, here, absolute, (numeric, home,) player; and unless that
   * found a token or dbref, exits ({@link #EXIT_PARENTS}: with parents), neighbors, possessions.
   */
  public void matchEverything(int key) {
    matchMe();
    matchHere();
    matchAbsolute();
    if ((key & NUMERIC) != 0) {
      matchNumeric();
    }
    if ((key & HOME) != 0) {
      matchHome();
    }
    matchPlayer();
    if (confidence >= CON_TOKEN) {
      return;
    }
    if ((key & NO_EXITS) == 0) {
      if ((key & EXIT_PARENTS) != 0) {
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

  /** {@code PureName}: the name as stored (no ANSI to strip yet), for an exit with its aliases. */
  private static String name(MushObject x) {
    return x.getName() == null ? "" : x.getName();
  }

  /** {@code absolute_name(1)}: {@code #} plus all digits ({@code parse_dbref}), a good object. */
  private static MushObject absolute(Database db, String string) {
    if (string.length() < 2 || string.charAt(0) != '#') {
      return null;
    }
    return parseDbref(db, string, 1, string.length());
  }

  /** {@code parse_dbref} on {@code string[from, to)}: all digits, naming a good object. */
  private static MushObject parseDbref(Database db, String string, int from, int to) {
    if (from >= to) {
      return null;
    }
    long number = 0;
    for (int i = from; i < to; i++) {
      char c = string.charAt(i);
      if (c < '0' || c > '9') {
        return null;
      }
      number = number * 10 + (c - '0');
      if (number > Integer.MAX_VALUE) {
        return null; // C's atoi saturates and the int cast goes negative: NOTHING
      }
    }
    MushObject object = db.get((int) number);
    return object != null && object.getType().isGood() ? object : null;
  }

  /**
   * {@code lookup_player(NOTHING, name, 1)}: {@code #n} naming a player (C's {@code is_number} +
   * {@code atoi}), else the player of that exact name (case-insensitive), else the one connected
   * player whose name starts with it ({@code find_connected_name}) -- unless that one is DARK
   * ({@code Hidden}). With no doer, {@code me} is no one.
   */
  private MushObject lookupPlayer(String name) {
    if (NameMatching.stringCompare(db.text(), name, "me")) {
      return null;
    }
    if (name.startsWith("#")) {
      String number = name.substring(1);
      if (!isNumber(number)) {
        return null;
      }
      MushObject object = db.get(atoi(number));
      return good(object) && object.getType() == ObjectType.PLAYER ? object : null;
    }
    MushObject connected = null;
    boolean ambiguous = false;
    for (MushObject object : db.objects()) {
      if (object.getType() != ObjectType.PLAYER || object.getName() == null) {
        continue;
      }
      if (db.text().equalsIgnoreCase(object.getName(), name)) {
        return good(object) ? object : null;
      }
      if (object.hasFlag(Flag.CONNECTED)
          && NameMatching.stringPrefix(db.text(), object.getName(), 0, name)) {
        // a second prefix match: find_connected_name says NOTHING
        ambiguous |= connected != null;
        connected = object;
      }
    }
    if (connected == null || ambiguous || connected.hasFlag(Flag.DARK)) {
      return null;
    }
    return connected;
  }

  /** {@code is_number}: optional sign, digits with an optional fraction, surrounding spaces. */
  private static boolean isNumber(String s) {
    int i = 0;
    int n = s.length();
    while (i < n && CLocale.isSpace(s.charAt(i))) {
      i++;
    }
    if (i < n && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i == n) {
        return false;
      }
    }
    boolean gotOne = i < n && isDigit(s.charAt(i));
    while (i < n && isDigit(s.charAt(i))) {
      i++;
    }
    if (i < n && s.charAt(i) == '.') {
      i++;
    }
    if (i < n && isDigit(s.charAt(i))) {
      gotOne = true;
    }
    while (i < n && isDigit(s.charAt(i))) {
      i++;
    }
    while (i < n && CLocale.isSpace(s.charAt(i))) {
      i++;
    }
    return gotOne && i == n;
  }

  /** C's {@code atoi} on an {@link #isNumber} string: the integer part, wrapping like a C int. */
  private static int atoi(String s) {
    int i = 0;
    while (CLocale.isSpace(s.charAt(i))) {
      i++;
    }
    boolean negative = s.charAt(i) == '-';
    if (s.charAt(i) == '-' || s.charAt(i) == '+') {
      i++;
    }
    long value = 0;
    while (i < s.length() && isDigit(s.charAt(i))) {
      value = Math.min(value * 10 + (s.charAt(i++) - '0'), Long.MAX_VALUE / 20);
    }
    return (int) (negative ? -value : value);
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  /**
   * {@code munge_space_for_match}: trims C-locale whitespace ({@code isspace}) and collapses inner
   * runs of it to single spaces. Runs on every object lookup ({@code u()}, {@code get()}, ...), so
   * it's a scan that returns {@code name} itself when there's nothing to change -- the usual case.
   */
  static String mungeSpace(String name) {
    int start = 0;
    int end = name.length();
    while (start < end && CLocale.isSpace(name.charAt(start))) {
      start++;
    }
    while (end > start && CLocale.isSpace(name.charAt(end - 1))) {
      end--;
    }
    boolean clean = start == 0 && end == name.length();
    for (int i = start; clean && i < end; i++) {
      char c = name.charAt(i);
      if (CLocale.isSpace(c) && (c != ' ' || CLocale.isSpace(name.charAt(i + 1)))) {
        clean = false;
      }
    }
    if (clean) {
      return name;
    }
    StringBuilder result = new StringBuilder(end - start);
    for (int i = start; i < end; i++) {
      char c = name.charAt(i);
      if (CLocale.isSpace(c)) {
        while (i + 1 < end && CLocale.isSpace(name.charAt(i + 1))) {
          i++;
        }
        result.append(' ');
      } else {
        result.append(c);
      }
    }
    return result.toString();
  }
}
