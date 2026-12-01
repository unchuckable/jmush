package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.ObjectFunctions.matchThing;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/**
 * Where things are: {@code loc}, {@code where}, {@code rloc}, {@code room}, {@code con}, {@code
 * next}, {@code lcon}, {@code xcon}, {@code exit}, {@code lexits}, {@code home}, {@code nearby} and
 * {@code locate} -- {@code functions.c}'s bodies over {@link Locations}, with its permission rules
 * ({@code locatable}, examinable, "you're in it", "it caused this", {@code exit_visible}). All
 * match their argument noisily, like C's {@code match_thing}.
 */
public final class LocationFunctions {

  private LocationFunctions() {
    // static provider class, do not instantiate
  }

  private static Value ref(DbRef ref) {
    return Value.of(ref.toString());
  }

  private static final Value NOTHING = Value.of(DbRef.NOTHING.toString());

  private static boolean good(MushObject x) {
    return x != null && x.getType().isGood();
  }

  private static boolean locatable(ExecutionContext ctx, MushObject it) {
    return AttributeAccess.locatable(ctx.database(), ctx.getExecutor(), it, ctx.getEnactor());
  }

  /**
   * {@code loc(obj)}: C's {@code Location} -- where a thing is, a room's dropto, an exit's
   * destination.
   */
  @MushFunction(name = "loc")
  public static Value loc(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    return locatable(ctx, it) ? ref(it.getLocation()) : NOTHING;
  }

  /** {@code where(obj)}: {@code where_is} -- like {@code loc()}, but an exit's source. */
  @MushFunction(name = "where")
  public static Value where(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    return locatable(ctx, it) ? ref(Locations.whereIs(it)) : NOTHING;
  }

  /**
   * {@code rloc(obj, levels)}: {@code Location} followed {@code levels} times (at most {@code
   * notify_recursion_limit}), stopping at anything without a location.
   */
  @MushFunction(name = "rloc")
  public static Value rloc(ExecutionContext ctx, Value name, Value levelsArg) {
    Database db = ctx.database();
    int levels = Math.min(levelsArg.atoi(), db.config().notifyRecursionLimit());
    MushObject it = matchThing(ctx, name.asString());
    if (!locatable(ctx, it)) {
      return NOTHING;
    }
    DbRef current = it.getDbRef();
    for (int i = 0; i < levels; i++) {
      MushObject object = db.get(current);
      if (!good(object) || !object.getType().hasLocation()) {
        break;
      }
      current = object.getLocation();
    }
    return ref(current);
  }

  /**
   * {@code room(obj)}: the first room found following {@code Location} outward (at most {@code
   * notify_recursion_limit} steps); a room that isn't locatable is still its own answer.
   */
  @MushFunction(name = "room")
  public static Value room(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (locatable(ctx, it)) {
      MushObject current = it;
      for (int count = db.config().notifyRecursionLimit(); count > 0; count--) {
        current = db.get(current.getLocation());
        if (!good(current)) {
          break;
        }
        if (current.getType() == ObjectType.ROOM) {
          return ref(current.getDbRef());
        }
      }
      return NOTHING;
    }
    return it != null && it.getType() == ObjectType.ROOM ? ref(it.getDbRef()) : NOTHING;
  }

  /**
   * {@code con(obj)}: the first of {@code obj}'s contents, if the executor can examine it, is in
   * it, or it caused this.
   */
  @MushFunction(name = "con")
  public static Value con(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it != null
        && it.getType().hasContents()
        && (AttributeAccess.examinable(ctx.database(), player, it)
            || Locations.whereIs(player).equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return ref(it.getContents());
    }
    return NOTHING;
  }

  /**
   * {@code lcon(obj)}: all of {@code obj}'s contents, newest first -- under {@code con()}'s rule,
   * except that "is in it" means C's {@code Location}, not {@code where_is}.
   */
  @MushFunction(name = "lcon")
  public static Value lcon(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it == null
        || !it.getType().hasContents()
        || !(AttributeAccess.examinable(db, player, it)
            || player.getLocation().equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return NOTHING;
    }
    StringBuilder out = new StringBuilder();
    for (MushObject thing : Locations.contents(db, it)) {
      if (out.length() > 0) {
        out.append(' ');
      }
      thing.getDbRef().appendTo(out);
    }
    return Value.of(out.toString());
  }

  /**
   * {@code exit(obj)}: the first exit of {@code obj}'s exits list the executor may see ({@code
   * exit_visible}, keyed on whether it can examine {@code obj} and whether {@code obj} is dark).
   * Unlike {@code lexits()}, no parents and no permission check beyond that.
   */
  @MushFunction(name = "exit")
  public static Value exit(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (!good(it) || !it.getType().hasExits() || !good(db.get(it.getExits()))) {
      return NOTHING;
    }
    MushObject player = ctx.getExecutor();
    boolean examinable = AttributeAccess.examinable(db, player, it);
    boolean dark = AttributeAccess.isDark(db, it);
    for (MushObject exit : Locations.exits(db, it)) {
      if (AttributeAccess.exitVisible(db, exit, player, examinable, dark, false)) {
        return ref(exit.getDbRef());
      }
    }
    return NOTHING;
  }

  /**
   * {@code lexits(obj)}: the exits of {@code obj} and of each of its parents (up to {@code
   * parent_recursion_limit} levels, {@code ITER_PARENTS}), each level newest first, as far as the
   * executor may see them ({@code exit_visible}: the level's examinability and darkness, plus the
   * darkness of {@code obj} itself). Only if the executor can examine {@code obj}, is in it, or it
   * caused this; else {@code #-1}.
   */
  @MushFunction(name = "lexits")
  public static Value lexits(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (!good(it) || !it.getType().hasExits()) {
      return NOTHING;
    }
    MushObject player = ctx.getExecutor();
    if (!AttributeAccess.examinable(db, player, it)
        && !Locations.whereIs(player).equals(it.getDbRef())
        && it != ctx.getEnactor()) {
      return NOTHING;
    }
    boolean baseDark = AttributeAccess.isDark(db, it);
    StringBuilder out = new StringBuilder();
    MushObject parent = it;
    for (int level = 0;
        good(parent) && level < db.config().parentRecursionLimit();
        level++, parent = db.get(parent.getParent())) {
      if (!parent.getType().hasExits()) {
        continue;
      }
      boolean examinable = AttributeAccess.examinable(db, player, parent);
      boolean dark = AttributeAccess.isDark(db, parent);
      for (MushObject exit : Locations.exits(db, parent)) {
        if (AttributeAccess.exitVisible(db, exit, player, examinable, dark, baseDark)) {
          if (out.length() > 0) {
            out.append(' ');
          }
          exit.getDbRef().appendTo(out);
        }
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code xcon(obj, first, last)}: {@code obj}'s contents from the {@code first}-th (1-based), at
   * most {@code last} of them -- under {@code lcon()}'s permission rule (examine it, be located in
   * it, or it caused this). Empty if {@code first} or {@code last} isn't positive. Like {@code
   * DOLIST}, the walk stops at a member linked to itself; unlike C, a longer cycle in a corrupt
   * database ends after as many steps as there are objects.
   */
  @MushFunction(name = "xcon")
  public static Value xcon(ExecutionContext ctx, Value name, Value firstArg, Value lastArg) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it == null
        || !it.getType().hasContents()
        || !(AttributeAccess.examinable(db, player, it)
            || player.getLocation().equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return NOTHING;
    }
    int first = firstArg.atoi();
    int last = lastArg.atoi();
    StringBuilder out = new StringBuilder();
    if (first > 0 && last > 0) {
      int limit = db.size();
      MushObject thing = db.get(it.getContents());
      for (int i = 1; i < first && i <= limit && linked(thing); i++) {
        thing = db.get(thing.getNext());
      }
      for (int i = 0; i < last && i <= limit && linked(thing); i++) {
        if (out.length() > 0) {
          out.append(' ');
        }
        thing.getDbRef().appendTo(out);
        thing = db.get(thing.getNext());
      }
    }
    return Value.of(out.toString());
  }

  /** In a contents walk: {@code thing} exists and isn't linked to itself (C's DOLIST stop). */
  private static boolean linked(MushObject thing) {
    return thing != null && !thing.getNext().equals(thing.getDbRef());
  }

  /**
   * {@code locate(looker, name, flags)}: {@code name} matched from {@code looker}'s perspective
   * ({@link ObjectMatching} with {@code looker} as the player). The looker must be controlled by
   * the executor, unless that sees all ({@code #-1 PERMISSION DENIED} otherwise). {@code flags}:
   * lowercase letters choose the searches, in order -- {@code a}bsolute, {@code c}arried exits,
   * {@code e}xits, {@code h}ere, {@code i}nventory, {@code m}e, {@code n}eighbors, {@code p}layer,
   * {@code *} everything; uppercase ones modify -- prefer {@code E}xits, {@code P}layers, {@code
   * R}ooms or {@code T}hings, check {@code L}ocks, {@code V}erbose (the executor is told why
   * nothing matched), {@code X} take one of several ties (C picks at random, jmush the last). An
   * ambiguous result is {@code #-2}, as C prints it.
   */
  @MushFunction(name = "locate")
  public static Value locate(ExecutionContext ctx, Value lookerArg, Value name, Value flagsArg) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject looker =
        AttributeAccess.seeAll(db, player)
            ? matchThing(ctx, lookerArg.asString())
            : ObjectFunctions.matchControlled(ctx, lookerArg.asString());
    if (!good(looker)) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    String flags = flagsArg.asString();
    ObjectType preferred = null;
    boolean checkLocks = false;
    boolean verbose = false;
    boolean multiple = false;
    for (int i = 0; i < flags.length(); i++) {
      switch (flags.charAt(i)) {
        case 'E' -> preferred = ObjectType.EXIT;
        case 'L' -> checkLocks = true;
        case 'P' -> preferred = ObjectType.PLAYER;
        case 'R' -> preferred = ObjectType.ROOM;
        case 'T' -> preferred = ObjectType.THING;
        case 'V' -> verbose = true;
        case 'X' -> multiple = true;
        default -> {
          // searches, below
        }
      }
    }
    String target = name.asString();
    ObjectMatching md =
        checkLocks
            ? ObjectMatching.initCheckKeys(
                db,
                looker,
                target,
                preferred,
                (p, t) -> Locks.couldDoit(ctx, p, t, BuiltinAttributes.LOCK))
            : ObjectMatching.init(db, looker, target, preferred);
    for (int i = 0; i < flags.length(); i++) {
      switch (flags.charAt(i)) {
        case 'a' -> md.matchAbsolute();
        case 'c' -> md.matchCarriedExitWithParents();
        case 'e' -> md.matchExitWithParents();
        case 'h' -> md.matchHere();
        case 'i' -> md.matchPossession();
        case 'm' -> md.matchMe();
        case 'n' -> md.matchNeighbor();
        case 'p' -> md.matchPlayer();
        case '*' -> md.matchEverything(ObjectMatching.EXIT_PARENTS);
        default -> {
          // modifiers, above
        }
      }
    }
    boolean ambiguous = !multiple && md.isAmbiguous();
    MushObject what = multiple ? md.lastResult() : md.result();
    if (verbose && (ambiguous || what == null)) {
      ctx.command()
          .notify(
              player.getDbRef(),
              ambiguous ? ObjectFunctions.AMBIGUOUS_MESSAGE : ObjectFunctions.NOMATCH_MESSAGE);
    }
    if (ambiguous) {
      return Value.of(DbRef.AMBIGUOUS.toString());
    }
    return what == null ? NOTHING : ref(what.getDbRef());
  }

  /**
   * {@code next(obj)}: the next member of the contents or exits list {@code obj} is in, if the
   * executor can examine that place, is it, or is there too. For an exit, the next one the executor
   * may see ({@code exit_visible}).
   */
  @MushFunction(name = "next")
  public static Value next(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (!good(it) || !it.getType().hasSiblings()) {
      return NOTHING;
    }
    DbRef locRef = Locations.whereIs(it);
    MushObject loc = db.get(locRef);
    boolean examinableHere = good(loc) && AttributeAccess.examinable(db, player, loc);
    if (!(examinableHere
        || locRef.equals(player.getDbRef())
        || locRef.equals(Locations.whereIs(player)))) {
      return NOTHING;
    }
    if (it.getType() != ObjectType.EXIT) {
      return ref(it.getNext());
    }
    boolean locationDark = loc != null && AttributeAccess.isDark(db, loc);
    for (MushObject exit : Locations.list(db, it.getDbRef())) {
      if (exit != it
          && AttributeAccess.exitVisible(db, exit, player, examinableHere, locationDark, false)) {
        return ref(exit.getDbRef());
      }
    }
    return NOTHING;
  }

  /**
   * {@code home(obj)}: a player's or thing's home -- for a room its unused home link, so {@code
   * #-1} even with a dropto (C checks {@code Has_home} before {@code Has_dropto}; oracle-verified)
   * -- or an exit's source. Only for objects the executor can examine.
   */
  @MushFunction(name = "home")
  public static Value home(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (!good(it) || !AttributeAccess.examinable(ctx.database(), ctx.getExecutor(), it)) {
      return NOTHING;
    }
    if (it.getType().hasHome()) {
      return ref(Locations.home(it));
    }
    if (it.getType().hasDropto()) {
      return ref(Locations.dropto(it));
    }
    if (it.getType() == ObjectType.EXIT) {
      return ref(Locations.whereIs(it));
    }
    return NOTHING;
  }

  /**
   * {@code nearby(obj1, obj2)}: {@code 1} if the two are near each other ({@code nearby}), provided
   * the executor controls or is near at least one of them; else {@code 0}.
   */
  @MushFunction(name = "nearby")
  public static Value nearby(ExecutionContext ctx, Value first, Value second) {
    Database db = ctx.database();
    MushObject obj1 = matchThing(ctx, first.asString());
    MushObject obj2 = matchThing(ctx, second.asString());
    MushObject player = ctx.getExecutor();
    if (!(AttributeAccess.nearbyOrControl(db, player, obj1)
        || AttributeAccess.nearbyOrControl(db, player, obj2))) {
      return Value.ofInt(0);
    }
    return Value.ofInt(Locations.nearby(obj1, obj2) ? 1 : 0);
  }
}
