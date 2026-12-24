package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Matching.matchThing;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.NOTHING;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ExitKey;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Parents;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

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

  private static boolean locatable(ExecutionContext ctx, MushObject it) {
    return AttributeAccess.locatable(ctx, ctx.getExecutor(), it, ctx.getEnactor());
  }

  /**
   * {@code loc(obj)}: C's {@code Location} -- where a thing is, a room's dropto, an exit's
   * destination.
   */
  @MushFunction(name = "loc", returns = ResultKind.DBREF)
  public static Value loc(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    return locatable(ctx, it) ? Value.ofDbRef(it.getLocation()) : NOTHING;
  }

  /** {@code where(obj)}: {@code where_is} -- like {@code loc()}, but an exit's source. */
  @MushFunction(name = "where", returns = ResultKind.DBREF)
  public static Value where(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    return locatable(ctx, it) ? Value.ofDbRef(Locations.whereIs(it)) : NOTHING;
  }

  /**
   * {@code rloc(obj, levels)}: {@code Location} followed {@code levels} times (at most {@code
   * notify_recursion_limit}), stopping at anything without a location.
   */
  @MushFunction(name = "rloc", returns = ResultKind.DBREF)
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
      if (!MushObject.isGood(object) || !object.getType().hasLocation()) {
        break;
      }
      current = object.getLocation();
    }
    return Value.ofDbRef(current);
  }

  /**
   * {@code room(obj)}: the first room found following {@code Location} outward (at most {@code
   * notify_recursion_limit} steps); a room that isn't locatable is still its own answer.
   */
  @MushFunction(name = "room", returns = ResultKind.DBREF)
  public static Value room(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (locatable(ctx, it)) {
      MushObject current = it;
      for (int count = db.config().notifyRecursionLimit(); count > 0; count--) {
        current = db.get(current.getLocation());
        if (!MushObject.isGood(current)) {
          break;
        }
        if (current.getType() == ObjectType.ROOM) {
          return Value.ofDbRef(current.getDbRef());
        }
      }
      return NOTHING;
    }
    return it != null && it.getType() == ObjectType.ROOM ? Value.ofDbRef(it.getDbRef()) : NOTHING;
  }

  /**
   * {@code con(obj)}: the first of {@code obj}'s contents, if the executor can examine it, is in
   * it, or it caused this.
   */
  @MushFunction(name = "con", returns = ResultKind.DBREF)
  public static Value con(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it != null
        && it.getType().hasContents()
        && (AttributeAccess.examinable(ctx, player, it)
            || Locations.whereIs(player).equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return Value.ofDbRef(it.getContents());
    }
    return NOTHING;
  }

  /**
   * {@code lcon(obj)}: all of {@code obj}'s contents, newest first -- under {@code con()}'s rule,
   * except that "is in it" means C's {@code Location}, not {@code where_is}.
   */
  @MushFunction(name = "lcon", returns = ResultKind.LIST)
  public static Value lcon(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it == null
        || !it.getType().hasContents()
        || !(AttributeAccess.examinable(ctx, player, it)
            || player.getLocation().equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return NOTHING;
    }
    return listOf(Locations.contents(db, it));
  }

  /**
   * {@code exit(obj)}: the first exit of {@code obj}'s exits list the executor may see ({@code
   * exit_visible}, keyed on whether it can examine {@code obj} and whether {@code obj} is dark).
   * Unlike {@code lexits()}, no parents and no permission check beyond that.
   */
  @MushFunction(name = "exit", returns = ResultKind.DBREF)
  public static Value exit(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it)
        || !it.getType().hasExits()
        || !MushObject.isGood(db.get(it.getExits()))) {
      return NOTHING;
    }
    MushObject player = ctx.getExecutor();
    Set<ExitKey> key = AttributeAccess.exitKey(ctx, player, it, null);
    for (MushObject exit : Locations.exits(db, it)) {
      if (AttributeAccess.exitVisible(ctx, exit, player, key)) {
        return Value.ofDbRef(exit.getDbRef());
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
  @MushFunction(name = "lexits", returns = ResultKind.LIST)
  public static Value lexits(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it) || !it.getType().hasExits()) {
      return NOTHING;
    }
    MushObject player = ctx.getExecutor();
    if (!AttributeAccess.examinable(ctx, player, it)
        && !Locations.whereIs(player).equals(it.getDbRef())
        && it != ctx.getEnactor()) {
      return NOTHING;
    }
    List<DbRef> found = new ArrayList<>();
    for (MushObject parent : Parents.chain(db, it)) {
      if (!parent.getType().hasExits()) {
        continue;
      }
      Set<ExitKey> key = AttributeAccess.exitKey(ctx, player, parent, it);
      for (MushObject exit : Locations.exits(db, parent)) {
        if (AttributeAccess.exitVisible(ctx, exit, player, key)) {
          found.add(exit.getDbRef());
        }
      }
    }
    return ListValue.ofDbRefs(found);
  }

  /**
   * {@code xcon(obj, first, last)}: {@code obj}'s contents from the {@code first}-th (1-based), at
   * most {@code last} of them -- under {@code lcon()}'s permission rule (examine it, be located in
   * it, or it caused this). Empty if {@code first} or {@code last} isn't positive. Like {@code
   * DOLIST}, the walk stops at a member linked to itself; unlike C, a longer cycle in a corrupt
   * database ends after as many steps as there are objects.
   */
  @MushFunction(name = "xcon", returns = ResultKind.LIST)
  public static Value xcon(ExecutionContext ctx, Value name, Value firstArg, Value lastArg) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (it == null
        || !it.getType().hasContents()
        || !(AttributeAccess.examinable(ctx, player, it)
            || player.getLocation().equals(it.getDbRef())
            || it == ctx.getEnactor())) {
      return NOTHING;
    }
    int first = firstArg.atoi();
    int last = lastArg.atoi();
    if (first <= 0 || last <= 0) {
      return ListValue.ofDbRefs(List.of());
    }
    List<MushObject> contents = Locations.contents(db, it);
    int from = (int) Math.min(contents.size(), first - 1L);
    int to = (int) Math.min(contents.size(), first - 1L + last);
    return listOf(contents.subList(from, to));
  }

  private static Value listOf(List<MushObject> objects) {
    List<String> refs = new ArrayList<>(objects.size());
    for (MushObject object : objects) {
      refs.add(Value.ofDbRef(object.getDbRef()).asString());
    }
    return ListValue.ofNumbers(refs);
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
  @MushFunction(name = "locate", returns = ResultKind.DBREF)
  public static Value locate(ExecutionContext ctx, Value lookerArg, Value name, Value flagsArg) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject looker =
        AttributeAccess.seeAll(db, player)
            ? matchThing(ctx, lookerArg.asString())
            : Matching.matchControlled(ctx, lookerArg.asString());
    if (!MushObject.isGood(looker)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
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
            ? ObjectMatching.initCheckKeys(ctx, looker, target, preferred)
            : ObjectMatching.init(ctx, looker, target, preferred);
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
              player.getDbRef(), ambiguous ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    if (ambiguous) {
      return Value.of(DbRef.AMBIGUOUS.toString());
    }
    return what == null ? NOTHING : Value.ofDbRef(what.getDbRef());
  }

  /**
   * {@code next(obj)}: the next member of the contents or exits list {@code obj} is in, if the
   * executor can examine that place, is it, or is there too. For an exit, the next one the executor
   * may see ({@code exit_visible}).
   */
  @MushFunction(name = "next", returns = ResultKind.DBREF)
  public static Value next(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, name.asString());
    MushObject player = ctx.getExecutor();
    if (!MushObject.isGood(it) || !it.getType().hasSiblings()) {
      return NOTHING;
    }
    DbRef locRef = Locations.whereIs(it);
    MushObject loc = db.get(locRef);
    boolean examinableHere = MushObject.isGood(loc) && AttributeAccess.examinable(ctx, player, loc);
    if (!(examinableHere
        || locRef.equals(player.getDbRef())
        || locRef.equals(Locations.whereIs(player)))) {
      return NOTHING;
    }
    if (it.getType() != ObjectType.EXIT) {
      return Value.ofDbRef(it.getNext());
    }
    // C reuses ex_here rather than examining the location again (which can run zone locks)
    Set<ExitKey> key = EnumSet.noneOf(ExitKey.class);
    if (examinableHere) {
      key.add(ExitKey.LOCATION_EXAMINABLE);
    }
    if (loc != null && AttributeAccess.isDark(db, loc)) {
      key.add(ExitKey.LOCATION_DARK);
    }
    for (MushObject exit : Locations.list(db, it.getDbRef())) {
      if (exit != it && AttributeAccess.exitVisible(ctx, exit, player, key)) {
        return Value.ofDbRef(exit.getDbRef());
      }
    }
    return NOTHING;
  }

  /**
   * {@code home(obj)}: a player's or thing's home -- for a room its unused home link, so {@code
   * #-1} even with a dropto (C checks {@code Has_home} before {@code Has_dropto}; oracle-verified)
   * -- or an exit's source. Only for objects the executor can examine.
   */
  @MushFunction(name = "home", returns = ResultKind.DBREF)
  public static Value home(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it) || !AttributeAccess.examinable(ctx, ctx.getExecutor(), it)) {
      return NOTHING;
    }
    if (it.getType().hasHome()) {
      return Value.ofDbRef(Locations.home(it));
    }
    if (it.getType().hasDropto()) {
      return Value.ofDbRef(Locations.dropto(it));
    }
    if (it.getType() == ObjectType.EXIT) {
      return Value.ofDbRef(Locations.whereIs(it));
    }
    return NOTHING;
  }

  /**
   * {@code nearby(obj1, obj2)}: {@code 1} if the two are near each other ({@code nearby}), provided
   * the executor controls or is near at least one of them; else {@code 0}.
   */
  @MushFunction(name = "nearby", returns = ResultKind.BOOLEAN)
  public static Value nearby(ExecutionContext ctx, Value first, Value second) {
    MushObject obj1 = matchThing(ctx, first.asString());
    MushObject obj2 = matchThing(ctx, second.asString());
    MushObject player = ctx.getExecutor();
    if (!(AttributeAccess.nearbyOrControl(ctx, player, obj1)
        || AttributeAccess.nearbyOrControl(ctx, player, obj2))) {
      return Value.ofInt(0);
    }
    return Value.ofInt(Locations.nearby(obj1, obj2) ? 1 : 0);
  }
}
