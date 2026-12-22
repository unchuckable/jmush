package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Quotas;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code object.c}'s destruction: {@code destroy_obj} and the type-specific {@code destroy_*}, and
 * {@code do_dbck} -- the free list, {@code check_dead_refs}, {@code check_floating} and {@code
 * purge_going}, which really destroys what {@code @destroy} only marked GOING -- and the chain
 * checks' visible part: GOING exits, and the exits of GOING locations, are destroyed, and what's in
 * a GOING location is sent home, before {@code check_floating}. Their repairs of corrupt lists
 * (which jmush's lists can't become, and which C only logs) aren't ported; nor are {@code
 * DBCK_FULL}'s checks, which no 3.0 command switch runs.
 */
public final class Destruction {

  private Destruction() {
    // static helpers, do not instantiate
  }

  private static boolean quiet(MushObject x) {
    return x.hasFlag(Flag.QUIET);
  }

  /** {@code Good_owner}: a good object that owns others -- a player. */
  private static boolean goodOwner(MushObject x) {
    return MushObject.isGood(x) && x.getType() == ObjectType.PLAYER;
  }

  /**
   * {@code destroy_obj(NOTHING, obj)} -- 3.0 always passes NOTHING: halts and drains what waits on
   * it, drops its runtime state, lets the modules clean up ({@code channel_clr}), refunds its
   * owner, and leaves clean garbage behind, owned by God and GOING. Assumes it's in no list.
   */
  static void destroyObject(ExecutionContext ctx, MushObject obj) {
    Database db = ctx.database();
    if (!MushObject.isGood(obj)) {
      return;
    }
    MushObject owner = db.get(obj.getOwner());
    boolean goodOwner = goodOwner(owner);
    db.clearTimeUsed(obj.getDbRef().number());
    if (db.queue().halt(db, DbRef.NOTHING, obj.getDbRef()) > 0
        && goodOwner
        && !quiet(obj)
        && !quiet(owner)) {
      Notify.notify(ctx, owner, "Halted.");
    }
    db.queue().drainAll(db, obj.getDbRef());
    obj.clearTransientState();
    db.cron().clear(obj.getDbRef(), null);
    Modules.of(db).objectDestroyed(ctx, obj);
    if (goodOwner && owner != obj) {
      int value =
          switch (obj.getType()) {
            case ROOM -> db.config().digCost();
            case THING -> Money.deposit(db, obj.getPennies());
            case EXIT -> db.config().openCost();
            case PLAYER -> obj.hasFlag(Flag.ROBOT) ? db.config().robotCost() : 0;
            default -> 1;
          };
      Money.payFees(db, owner, -value, -Quotas.cost(db, obj.getType()), obj.getType());
      if (!quiet(owner) && !quiet(obj)) {
        Notify.notify(
            ctx,
            owner,
            "You get back your "
                + value
                + " "
                + db.config().moneyNameSingular()
                + " deposit for "
                + ObjectNames.withDbRef(obj)
                + ".");
      }
    }
    for (AttributeDefinition attribute : List.copyOf(obj.getAttributes().keySet())) {
      obj.clearAttribute(attribute);
    }
    obj.setName("");
    obj.setType(ObjectType.GARBAGE);
    obj.setFlags(EnumSet.of(Flag.GOING));
    obj.setPowers(Set.of());
    obj.setLocation(DbRef.NOTHING);
    obj.setContents(DbRef.NOTHING);
    obj.setExits(DbRef.NOTHING);
    obj.setNext(DbRef.NOTHING);
    obj.setLink(DbRef.NOTHING);
    obj.setOwner(Database.GOD);
    obj.setPennies(0);
    obj.setParent(DbRef.NOTHING);
    obj.setZone(DbRef.NOTHING);
  }

  /**
   * {@code empty_obj}: {@code obj}'s contents go home (a new home if it was {@code obj}), each
   * dropping its keys, and its exits are destroyed. Stops at a list member that isn't where the
   * list says, as C does.
   */
  static void emptyObject(ExecutionContext ctx, MushObject obj) {
    Database db = ctx.database();
    for (MushObject targ : Locations.contents(db, obj)) {
      if (!targ.getType().hasLocation() || !targ.getLocation().equals(obj.getDbRef())) {
        break;
      }
      targ.setLocation(DbRef.NOTHING);
      targ.setNext(DbRef.NOTHING);
      if (Locations.home(targ).equals(obj.getDbRef())) {
        targ.setLink(BuildCommands.newHome(ctx, targ));
      }
      Movement.viaGeneric(ctx, targ, DbRef.HOME, null, 0);
      Movement.divest(ctx, targ);
    }
    for (MushObject targ : Locations.exits(db, obj)) {
      if (targ.getType() != ObjectType.EXIT || !targ.getExits().equals(obj.getDbRef())) {
        break;
      }
      destroyObject(ctx, targ);
    }
  }

  /** {@code destroy_exit}: out of its source's exit list, then destroyed. */
  static void destroyExit(ExecutionContext ctx, MushObject exit) {
    Database db = ctx.database();
    MushObject source = db.get(exit.getExits());
    if (source != null) {
      source.setExits(Locations.removeFirst(db, source.getExits(), exit));
    }
    destroyObject(ctx, exit);
  }

  /** {@code destroy_thing}: moved nowhere (its owner the cause), emptied, destroyed. */
  static void destroyThing(ExecutionContext ctx, MushObject thing) {
    Movement.viaGeneric(ctx, thing, DbRef.NOTHING, ctx.database().get(thing.getOwner()), 0);
    emptyObject(ctx, thing);
    destroyObject(ctx, thing);
  }

  /**
   * {@code destroy_player}: booted, its queue halted, what it owns {@code @chown}ed to whoever
   * destroyed it ({@code Destroyer}), moved nowhere, the modules told ({@code comsys_chown}), then
   * destroyed; the destroyer hears how many objects it got.
   */
  static void destroyPlayer(ExecutionContext ctx, MushObject victim) {
    Database db = ctx.database();
    AttributeValue destroyer = victim.getAttribute(BuiltinAttributes.DESTROYER);
    MushObject player = db.get(CNumbers.atoi(destroyer == null ? "" : destroyer.text()));
    if (player == null) {
      player = db.get(Database.GOD);
    }
    db.connections().boot(victim, "You have been destroyed!");
    db.queue().halt(db, victim.getDbRef(), DbRef.NOTHING);
    int count = ChownCommands.chownAll(db, victim, player, player, 0);
    Movement.viaGeneric(ctx, victim, DbRef.NOTHING, player, 0);
    MushObject heir = db.get(player.getOwner());
    Modules.of(db).playerDestroyed(ctx, victim, heir != null ? heir : player);
    destroyObject(ctx, victim);
    Notify.notifyQuiet(ctx, player, "(" + count + " objects @chowned to you)");
  }

  /** {@code purge_going}: every GOING object is destroyed, by type, in dbref order. */
  static void purgeGoing(ExecutionContext ctx) {
    Database db = ctx.database();
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null || !x.hasFlag(Flag.GOING)) {
        continue;
      }
      if (x.getType() != ObjectType.GARBAGE && !destroy(ctx, x)) {
        destroyObject(ctx, x);
      }
    }
  }

  /**
   * Destroys {@code x} now, the way its type needs ({@code destroy_player}, {@code empty_obj} and
   * {@code destroy_obj} for a room, {@code destroy_thing}, {@code destroy_exit}); false for any
   * other type, left alone.
   */
  static boolean destroy(ExecutionContext ctx, MushObject x) {
    switch (x.getType()) {
      case PLAYER -> destroyPlayer(ctx, x);
      case ROOM -> {
        emptyObject(ctx, x);
        destroyObject(ctx, x);
      }
      case THING -> destroyThing(ctx, x);
      case EXIT -> destroyExit(ctx, x);
      default -> {
        return false;
      }
    }
    return true;
  }

  /** Tells {@code x}'s owner {@code what} happened to {@code x}, unless either is QUIET. */
  private static void tellOwner(ExecutionContext ctx, MushObject x, String what) {
    MushObject owner = ctx.database().get(x.getOwner());
    if (goodOwner(owner) && !quiet(x) && !quiet(owner)) {
      Notify.notify(ctx, owner, what + " " + ObjectNames.withDbRef(x));
    }
  }

  /** Whether {@code ref} names a good object that is GOING. */
  private static boolean going(Database db, DbRef ref) {
    MushObject x = db.get(ref);
    return MushObject.isGood(x) && x.hasFlag(Flag.GOING);
  }

  /**
   * {@code check_dead_refs}: references to GOING objects are cleared (parents, zones, droptos),
   * reset (homes) or spread (an exit leading to one goes too), with a word to the owner; invalid
   * ones are repaired quietly, as C only logs them.
   */
  static void checkDeadRefs(ExecutionContext ctx) {
    Database db = ctx.database();
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null) {
        continue;
      }
      if (MushObject.isGood(db.get(x.getParent()))) {
        if (going(db, x.getParent())) {
          x.setParent(DbRef.NOTHING);
          tellOwner(ctx, x, "Parent cleared on");
        }
      } else if (!x.getParent().equals(DbRef.NOTHING)) {
        x.setParent(DbRef.NOTHING);
      }
      if (MushObject.isGood(db.get(x.getZone()))) {
        if (going(db, x.getZone())) {
          x.setZone(DbRef.NOTHING);
          tellOwner(ctx, x, "Zone cleared on");
        }
      } else if (!x.getZone().equals(DbRef.NOTHING)) {
        x.setZone(DbRef.NOTHING);
      }
      switch (x.getType()) {
        case PLAYER, THING -> {
          if (x.hasFlag(Flag.GOING)) {
            break;
          }
          DbRef home = x.getLink();
          if (MushObject.isGood(db.get(home))) {
            if (going(db, home)) {
              x.setLink(BuildCommands.newHome(ctx, x));
              tellOwner(ctx, x, "Home reset on");
            }
          } else if (!home.equals(DbRef.NOTHING)) {
            x.setLink(BuildCommands.newHome(ctx, x));
          }
          if (!MushObject.isGood(db.get(x.getLocation()))) {
            x.setLocation(DbRef.NOTHING);
            x.setNext(DbRef.NOTHING);
            Movement.moveObject(ctx, x, DbRef.HOME);
          }
          if (x.getNext().equals(x.getDbRef())) {
            x.setNext(DbRef.NOTHING);
          }
        }
        case ROOM -> {
          DbRef dropto = x.getLocation();
          if (MushObject.isGood(db.get(dropto))) {
            if (going(db, dropto)) {
              x.setLocation(DbRef.NOTHING);
              tellOwner(ctx, x, "Dropto removed from");
            }
          } else if (!dropto.equals(DbRef.NOTHING) && !dropto.equals(DbRef.HOME)) {
            x.setLocation(DbRef.NOTHING);
          }
        }
        case EXIT -> {
          DbRef destination = x.getLocation();
          if (MushObject.isGood(db.get(destination))) {
            if (going(db, destination)) {
              x.addFlag(Flag.GOING);
            }
          } else if (!destination.equals(DbRef.NOTHING)
              && !destination.equals(DbRef.HOME)
              && !destination.equals(DbRef.AMBIGUOUS)) {
            x.addFlag(Flag.GOING);
          }
          if (x.getNext().equals(x.getDbRef())) {
            x.setNext(DbRef.NOTHING);
          }
        }
        default -> {}
      }
      checkForwardList(db, x);
      if (!MushObject.isGood(db.get(x.getOwner()))) {
        x.setOwner(Database.GOD);
        db.queue().halt(db, DbRef.NOTHING, x.getDbRef());
        x.addFlag(Flag.HALTED);
      }
    }
  }

  /**
   * {@code check_dead_refs}' forward-list part: a list naming a GOING or bad object is rewritten
   * without it ({@code fwdlist_rewrite}: {@code #n} and a space each). jmush reads the list from
   * its text, so this considers every {@code #<digits>} word in it -- C only those it accepted when
   * the list was set.
   */
  private static void checkForwardList(Database db, MushObject x) {
    if (!x.hasFlag(Flag.HAS_FORWARDLIST)) {
      return;
    }
    AttributeValue value = x.getAttribute(BuiltinAttributes.FORWARDLIST);
    if (value == null) {
      return;
    }
    String list = value.text();
    StringBuilder kept = new StringBuilder();
    boolean dirty = false;
    int i = CLocale.skipSpace(list, 0);
    while (i < list.length()) {
      int start = i;
      i = CLocale.skipNonSpace(list, start);
      if (start + 1 < i && list.charAt(start) == '#' && CLocale.isDigit(list.charAt(start + 1))) {
        MushObject target = db.get(CNumbers.atoi(list.substring(start + 1, i)));
        if (!MushObject.isGood(target) || target.hasFlag(Flag.GOING)) {
          dirty = true;
        } else {
          kept.append('#').append(target.getDbRef().number()).append(' ');
        }
      }
      i = CLocale.skipSpace(list, i);
    }
    if (dirty) {
      x.setAttribute(
          BuiltinAttributes.FORWARDLIST,
          new AttributeValue(kept.toString(), value.owner(), value.flags()));
    }
  }

  /**
   * A location {@code check_loc_exits}/{@code check_loc_contents} walk: good, no exit, not GOING.
   */
  private static boolean checkedLocation(MushObject loc) {
    return MushObject.isGood(loc) && loc.getType() != ObjectType.EXIT && !loc.hasFlag(Flag.GOING);
  }

  /**
   * {@code check_exit_chains}: every exit list of a location that isn't GOING drops (and destroys)
   * its GOING exits; then every exit no such list holds -- one of a GOING location -- is destroyed.
   */
  static void checkExitChains(ExecutionContext ctx) {
    Database db = ctx.database();
    BitSet marked = new BitSet(db.top());
    for (int i = 0; i < db.top(); i++) {
      MushObject loc = db.get(i);
      if (!checkedLocation(loc) || marked.get(i)) {
        continue;
      }
      marked.set(i);
      MushObject back = null;
      DbRef current = loc.getExits();
      while (!current.equals(DbRef.NOTHING)) {
        MushObject exit = db.get(current);
        if (!MushObject.isGood(exit)
            || exit.getType() != ObjectType.EXIT
            || marked.get(current.number())) {
          // a corrupt list: C ends it here
          if (back != null) {
            back.setNext(DbRef.NOTHING);
          } else {
            loc.setExits(DbRef.NOTHING);
          }
          break;
        }
        DbRef next = exit.getNext();
        if (exit.hasFlag(Flag.GOING)) {
          if (back != null) {
            back.setNext(next);
          } else {
            loc.setExits(next);
          }
          destroyObject(ctx, exit);
        } else {
          marked.set(current.number());
          back = exit;
        }
        current = next;
      }
    }
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && x.getType() == ObjectType.EXIT && !marked.get(i)) {
        destroyObject(ctx, x);
      }
    }
  }

  /**
   * {@code check_contents_chains}: what's in a contents list of a location that isn't GOING stays;
   * every other player or thing that isn't GOING -- one inside a GOING location -- is sent home.
   */
  static void checkContentsChains(ExecutionContext ctx) {
    Database db = ctx.database();
    // one more than the last location whose list holds the object; 0: none does
    int[] listedBy = new int[db.top()];
    for (int i = 0; i < db.top(); i++) {
      MushObject loc = db.get(i);
      if (!checkedLocation(loc)) {
        continue;
      }
      MushObject back = null;
      DbRef current = loc.getContents();
      while (!current.equals(DbRef.NOTHING)) {
        MushObject obj = db.get(current);
        if (obj == null
            || obj.getType() == ObjectType.EXIT
            || obj.getType() == ObjectType.ROOM
            || listedBy[current.number()] == i + 1) {
          // a corrupt list: C ends it here (but goes round one that leads back into itself forever)
          if (back != null) {
            back.setNext(DbRef.NOTHING);
          } else {
            loc.setContents(DbRef.NOTHING);
          }
          break;
        }
        DbRef next = obj.getNext();
        if (obj.getType() == ObjectType.GARBAGE) {
          // C filters GOING garbage out silently
          if (back != null) {
            back.setNext(next);
          } else {
            loc.setContents(next);
          }
        } else {
          listedBy[current.number()] = i + 1;
          back = obj;
        }
        current = next;
      }
    }
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && !x.hasFlag(Flag.GOING) && listedBy[i] == 0 && x.getType().hasLocation()) {
        x.setLocation(DbRef.NOTHING);
        x.setNext(DbRef.NOTHING);
        Movement.viaGeneric(ctx, x, DbRef.HOME, null, 0);
      }
    }
  }

  /**
   * {@code check_floating}: rooms that can't be reached by exits from the starting room, aren't
   * FLOATING and aren't GOING are reported to their owners (unless the owner is FLOATING).
   */
  static void checkFloating(ExecutionContext ctx) {
    Database db = ctx.database();
    // C's markbits: what's left marked afterwards (the reachable places) is what @apply_marked sees
    db.markAll(false);
    BitSet marked = db.marks();
    Deque<MushObject> pending = new ArrayDeque<>();
    MushObject start = db.get(db.config().playerStartingRoom());
    if (MushObject.isGood(start)) {
      marked.set(start.getDbRef().number());
      pending.push(start);
    }
    while (!pending.isEmpty()) {
      MushObject loc = pending.pop();
      for (MushObject exit : Locations.exits(db, loc)) {
        MushObject destination = db.get(exit.getLocation());
        if (MushObject.isGood(destination) && !marked.get(destination.getDbRef().number())) {
          marked.set(destination.getDbRef().number());
          pending.push(destination);
        }
      }
    }
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null
          || x.getType() != ObjectType.ROOM
          || x.hasFlag(Flag.FLOATING)
          || x.hasFlag(Flag.GOING)
          || marked.get(i)) {
        continue;
      }
      MushObject owner = db.get(x.getOwner());
      if (goodOwner(owner) && !owner.hasFlag(Flag.FLOATING)) {
        Notify.notify(ctx, owner, "You own a floating room: " + ObjectNames.withDbRef(x));
      }
    }
  }

  /**
   * {@code do_dbck}: rebuild the free list, clear references to GOING objects, check the exit and
   * contents lists, report floating rooms, and destroy everything GOING. {@code player} (null for
   * the automatic check) hears "Done." unless QUIET.
   */
  public static void dbck(ExecutionContext ctx, MushObject player) {
    ctx.database().makeFreelist();
    checkDeadRefs(ctx);
    checkExitChains(ctx);
    checkContentsChains(ctx);
    checkFloating(ctx);
    purgeGoing(ctx);
    if (player != null && !quiet(player)) {
      Notify.notify(ctx, player, "Done.");
    }
  }
}
