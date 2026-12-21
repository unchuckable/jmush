package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.PatchAttributes;
import com.github.unchuckable.jmush.mushcode.AttributeHooks;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Hearing;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code move.c}'s movement: {@code move_object} (the move and the look around), {@code
 * move_via_generic}/{@code _exit}/{@code _teleport} with their leave/enter messages, {@code
 * move_exit}, droptos and {@code divest_object}. A {@code null} cause is C's NOTHING. Messages and
 * actions go through {@link Verbs}.
 */
final class Movement {

  /** {@code HUSH_ENTER}: no enter messages. */
  static final int HUSH_ENTER = 1;

  /** {@code HUSH_LEAVE}: no leave messages. */
  static final int HUSH_LEAVE = 2;

  /** {@code HUSH_EXIT}: no exit success/drop/fail messages. */
  static final int HUSH_EXIT = 4;

  /** {@code NOGO_MESSAGE}. */
  static final String NOGO_MESSAGE = "You can't go that way.";

  private Movement() {
    // static helpers, do not instantiate
  }

  /** {@code dest}, with HOME meaning {@code thing}'s home. */
  private static DbRef resolve(MushObject thing, DbRef dest) {
    return dest.equals(DbRef.HOME) ? Locations.home(thing) : dest;
  }

  /** {@code Dark(x) && Wizard(x)}. */
  private static boolean darkWizard(Database db, MushObject x) {
    return AttributeAccess.isWizard(db, x) && AttributeAccess.isDark(db, x);
  }

  /**
   * Whether leaving or entering {@code loc} is quiet: unless {@code loc} is a wizard's, neither is
   * dark, or {@code thing} hears and isn't a dark wizard.
   */
  private static boolean unseen(Database db, MushObject thing, MushObject loc, boolean canHear) {
    return !(AttributeAccess.isWizard(db, loc)
        || (!AttributeAccess.isDark(db, thing) && !AttributeAccess.isDark(db, loc))
        || (canHear && !darkWizard(db, thing)));
  }

  /** {@code process_leave_loc}. */
  private static void leaveLocation(
      ExecutionContext ctx,
      MushObject thing,
      DbRef dest,
      MushObject cause,
      boolean canHear,
      int hush) {
    Database db = ctx.database();
    DbRef locRef = thing.getLocation();
    if (locRef.equals(DbRef.NOTHING) || locRef.equals(dest)) {
      return;
    }
    MushObject loc = db.get(locRef);
    if (loc == null) {
      return;
    }
    DbRef target = resolve(thing, dest);
    if (thing.hasFlag(Flag.HTML)) {
      Looking.notifyHtml(ctx, thing, "<xch_page clear=links>");
    }
    boolean quiet = unseen(db, thing, loc, canHear) || (hush & HUSH_LEAVE) != 0;
    Verbs.didIt(ctx, thing, loc)
        .message(
            !db.config().terseShowsMoveMessages() && thing.hasFlag(Flag.TERSE)
                ? null
                : BuiltinAttributes.LEAVE,
            null)
        .others(quiet ? null : BuiltinAttributes.OLEAVE, null)
        .action(
            !quiet || (db.config().darkActions() && (hush & HUSH_LEAVE) == 0)
                ? BuiltinAttributes.ALEAVE
                : null)
        .perform();
    MushObject destination = db.get(target);
    if (!target.equals(DbRef.NOTHING) && !quiet && destination != null) {
      Verbs.didIt(ctx, thing, destination).others(BuiltinAttributes.OXENTER, null).perform();
    }
    if (!quiet && !thing.hasFlag(Flag.BLIND) && !loc.hasFlag(Flag.BLIND)) {
      if ((!AttributeAccess.isDark(db, thing) && !AttributeAccess.isDark(db, loc))
          || (canHear && !darkWizard(db, thing))) {
        Notify.notifyExcept2(ctx, loc, thing, thing, cause, thing.getName() + " has left.");
      }
    }
  }

  /** {@code process_enter_loc}. */
  private static void enterLocation(
      ExecutionContext ctx,
      MushObject thing,
      DbRef src,
      MushObject cause,
      boolean canHear,
      int hush) {
    Database db = ctx.database();
    DbRef locRef = thing.getLocation();
    if (locRef.equals(DbRef.NOTHING) || locRef.equals(src)) {
      return;
    }
    MushObject loc = db.get(locRef);
    if (loc == null) {
      return;
    }
    Looking.showVrmlUrl(ctx, thing, loc);
    boolean quiet = unseen(db, thing, loc, canHear) || (hush & HUSH_ENTER) != 0;
    Verbs.didIt(ctx, thing, loc)
        .message(
            !db.config().terseShowsMoveMessages() && thing.hasFlag(Flag.TERSE)
                ? null
                : BuiltinAttributes.ENTER,
            null)
        .others(quiet ? null : BuiltinAttributes.OENTER, null)
        .action(
            !quiet || (db.config().darkActions() && (hush & HUSH_ENTER) == 0)
                ? BuiltinAttributes.AENTER
                : null)
        .perform();
    MushObject source = db.get(src);
    if (!src.equals(DbRef.NOTHING) && !quiet && source != null) {
      Verbs.didIt(ctx, thing, source).others(BuiltinAttributes.OXLEAVE, null).perform();
    }
    if (!quiet
        && canHear
        && !thing.hasFlag(Flag.BLIND)
        && !loc.hasFlag(Flag.BLIND)
        && !darkWizard(db, thing)) {
      Notify.notifyExcept2(ctx, loc, thing, thing, cause, thing.getName() + " has arrived.");
    }
  }

  /** {@code move_object}: the list surgery, then {@code thing} looks around. */
  static void moveObject(ExecutionContext ctx, MushObject thing, DbRef dest) {
    DbRef target = resolve(thing, dest);
    Database db = ctx.database();
    boolean hooked =
        db.config().patchEnabled(ProductionPatch.MOVEHOOK)
            && (thing.getType() == ObjectType.THING || thing.getType() == ObjectType.PLAYER);
    DbRef source = thing.getLocation();
    if (hooked) {
      moveHook(
          ctx, db.config().movehookBefore(), PatchAttributes.MOVEBEFOREHOOK, thing, source, target);
    }
    Locations.move(db, thing, target);
    Looking.lookIn(ctx, thing, target, Looking.SHOW_EXITS | Looking.OBEY_TERSE);
    findMoney(ctx, thing, db.get(target));
    if (hooked) {
      moveHook(
          ctx, db.config().movehookAfter(), PatchAttributes.MOVEAFTERHOOK, thing, target, source);
    }
  }

  /**
   * {@code MOVEHOOK}: a move hook with the mover as {@code %0}, then two locations -- from and to
   * before the move, to and from after it (as described). Guesses: the hooks run around the whole
   * of {@code move_object} (after it the mover has looked), the mover is the enactor, and moves
   * that don't go through {@code move_object} (a new player's or guest's placement) aren't hooked.
   */
  private static void moveHook(
      ExecutionContext ctx,
      int hookObject,
      AttributeDefinition attribute,
      MushObject thing,
      DbRef first,
      DbRef second) {
    AttributeHooks.call(
        ctx,
        hookObject,
        attribute,
        thing,
        List.of(Value.ofDbRef(thing.getDbRef()), Value.ofDbRef(first), Value.ofDbRef(second)));
  }

  /** {@code move_object}'s penny check: wandering where one has no control may find a coin. */
  private static void findMoney(ExecutionContext ctx, MushObject thing, MushObject dest) {
    Database db = ctx.database();
    int chance = db.config().findMoneyChance();
    if (chance > 0
        && thing.getType() == ObjectType.PLAYER
        && thing.getPennies() < db.config().earnLimit()
        && (dest == null || !AttributeAccess.controls(ctx, thing, dest))
        && db.random().nextInt(chance) == 0) {
      Money.giveTo(db, thing, 1);
      Notify.notify(ctx, thing, "You found a " + db.config().moneyNameSingular() + "!");
    }
  }

  /** {@code move_via_generic}: leave, move, {@code Move}, enter. */
  static void viaGeneric(
      ExecutionContext ctx, MushObject thing, DbRef dest, MushObject cause, int hush) {
    DbRef target = resolve(thing, dest);
    DbRef src = thing.getLocation();
    boolean canHear = Hearing.isHearer(ctx, thing);
    leaveLocation(ctx, thing, target, cause, canHear, hush);
    moveObject(ctx, thing, target);
    Verbs.didIt(ctx, thing, thing)
        .message(BuiltinAttributes.MOVE, null)
        .others(BuiltinAttributes.OMOVE, null)
        .action(BuiltinAttributes.AMOVE)
        .perform();
    enterLocation(ctx, thing, src, cause, canHear, hush);
  }

  /** {@code move_via_exit}: the exit's success and drop messages around a generic move. */
  static void viaExit(
      ExecutionContext ctx,
      MushObject thing,
      DbRef dest,
      MushObject cause,
      MushObject exit,
      int hush) {
    Database db = ctx.database();
    DbRef target = resolve(thing, dest);
    DbRef src = thing.getLocation();
    boolean canHear = Hearing.isHearer(ctx, thing);
    boolean quiet = darkWizard(db, thing) || (hush & HUSH_EXIT) != 0;
    boolean action = !quiet || (db.config().darkActions() && (hush & HUSH_EXIT) == 0);
    boolean terse = !db.config().terseShowsMoveMessages() && thing.hasFlag(Flag.TERSE);
    Verbs.didIt(ctx, thing, exit)
        .message(terse ? null : BuiltinAttributes.SUCC, null)
        .others(quiet ? null : BuiltinAttributes.OSUCC, null)
        .action(action ? BuiltinAttributes.ASUCC : null)
        .perform();
    leaveLocation(ctx, thing, target, cause, canHear, hush);
    moveObject(ctx, thing, target);
    Verbs.didIt(ctx, thing, exit)
        .message(terse ? null : BuiltinAttributes.DROP, null)
        .others(quiet ? null : BuiltinAttributes.ODROP, null)
        .action(action ? BuiltinAttributes.ADROP : null)
        .perform();
    Verbs.didIt(ctx, thing, thing)
        .message(BuiltinAttributes.MOVE, null)
        .others(BuiltinAttributes.OMOVE, null)
        .action(BuiltinAttributes.AMOVE)
        .perform();
    enterLocation(ctx, thing, src, cause, canHear, hush);
    stickyDropto(ctx, db.get(src), thing);
  }

  /**
   * {@code move_via_teleport}: unless going home, every location up to the room (at most {@code
   * notify_recursion_limit}) must let {@code thing} out ({@code TeloutLock}); then the teleport
   * messages around a generic move, divesting and the sticky dropto. False if it was refused.
   */
  static boolean viaTeleport(
      ExecutionContext ctx, MushObject thing, DbRef dest, MushObject cause, int hush) {
    Database db = ctx.database();
    DbRef src = thing.getLocation();
    MushObject source = db.get(src);
    if (!dest.equals(DbRef.HOME) && MushObject.isGood(source)) {
      MushObject current = source;
      for (int count = db.config().notifyRecursionLimit(); count > 0; count--) {
        if (!Locks.couldDoit(ctx, thing, current, BuiltinAttributes.LTELOUT)) {
          String failure;
          if (thing == cause || cause == null) {
            failure = "You can't teleport out!";
          } else {
            failure = "You can't be teleported out!";
            Notify.notifyQuiet(ctx, cause, "You can't teleport that out!");
          }
          Verbs.didIt(ctx, thing, source)
              .message(BuiltinAttributes.TOFAIL, failure)
              .others(BuiltinAttributes.OTOFAIL, null)
              .action(BuiltinAttributes.ATOFAIL)
              .perform();
          return false;
        }
        if (current.getType() == ObjectType.ROOM) {
          break;
        }
        current = db.get(current.getLocation());
        if (current == null) {
          break; // C would read past the database; nothing to check there
        }
      }
    }
    DbRef target = resolve(thing, dest);
    boolean canHear = Hearing.isHearer(ctx, thing);
    if ((hush & HUSH_LEAVE) == 0) {
      Verbs.didIt(ctx, thing, thing).others(BuiltinAttributes.OXTPORT, null).perform();
    }
    leaveLocation(ctx, thing, target, null, canHear, hush);
    moveObject(ctx, thing, target);
    if ((hush & HUSH_ENTER) == 0) {
      Verbs.didIt(ctx, thing, thing)
          .message(BuiltinAttributes.TPORT, null)
          .others(BuiltinAttributes.OTPORT, null)
          .action(BuiltinAttributes.ATPORT)
          .perform();
    }
    Verbs.didIt(ctx, thing, thing)
        .message(BuiltinAttributes.MOVE, null)
        .others(BuiltinAttributes.OMOVE, null)
        .action(BuiltinAttributes.AMOVE)
        .perform();
    enterLocation(ctx, thing, src, null, canHear, hush);
    divest(ctx, thing);
    stickyDropto(ctx, source, thing);
    return true;
  }

  /**
   * {@code find_var_dest}: a variable exit's destination, its {@code ExitTo} evaluated (registers
   * kept); NOTHING unless the result starts with {@code #}.
   */
  private static DbRef variableDestination(
      ExecutionContext ctx, MushObject player, MushObject exit) {
    String text =
        AttributeAccess.getInherited(ctx.database(), exit, BuiltinAttributes.EXITVARDEST).text();
    if (text.isEmpty()) {
      return DbRef.NOTHING;
    }
    CommandState.RegisterSnapshot saved = ctx.command().saveRegisters();
    String result;
    try {
      result =
          ctx.parser()
              .evaluate(ctx.withFrame(exit, player, List.of()), text, EvalFlags.FIGNORE)
              .asString();
    } finally {
      ctx.command().restoreRegisters(saved);
    }
    if (result.isEmpty() || result.charAt(0) != '#') {
      return DbRef.NOTHING;
    }
    return new DbRef(CNumbers.parseDbref(result, 1, result.length()));
  }

  /**
   * {@code move_exit}: through {@code exit} if its destination is good and its lock passes (into a
   * player or thing also divesting), else the exit's failure messages.
   */
  static void moveExit(
      ExecutionContext ctx,
      MushObject player,
      MushObject exit,
      boolean divest,
      String failure,
      int hush) {
    Database db = ctx.database();
    DbRef locRef = exit.getLocation();
    if (locRef.equals(DbRef.HOME)) {
      locRef = Locations.home(player);
    } else if (locRef.equals(DbRef.AMBIGUOUS)) {
      locRef = variableDestination(ctx, player, exit);
    }
    MushObject loc = db.get(locRef);
    if (MushObject.isGood(loc) && Locks.couldDoit(ctx, player, exit, BuiltinAttributes.LOCK)) {
      switch (loc.getType()) {
        case ROOM -> {
          viaExit(ctx, player, locRef, null, exit, hush);
          if (divest) {
            divest(ctx, player);
          }
        }
        case PLAYER, THING -> {
          if (loc.hasFlag(Flag.GOING)) {
            Notify.notify(ctx, player, NOGO_MESSAGE);
            return;
          }
          viaExit(ctx, player, locRef, null, exit, hush);
          divest(ctx, player);
        }
        case EXIT -> Notify.notify(ctx, player, NOGO_MESSAGE);
        default -> {
          // GARBAGE is not good
        }
      }
    } else {
      boolean dark = AttributeAccess.isDark(db, player);
      boolean hushed = (hush & HUSH_EXIT) != 0;
      Verbs.didIt(ctx, player, exit)
          .message(BuiltinAttributes.FAIL, failure)
          .others(dark || hushed ? null : BuiltinAttributes.OFAIL, null)
          .action(hushed || (dark && !db.config().darkActions()) ? null : BuiltinAttributes.AFAIL)
          .perform();
    }
  }

  /** {@code divest_object}: KEY things {@code thing} doesn't control go home. */
  static void divest(ExecutionContext ctx, MushObject thing) {
    for (MushObject current : Locations.contents(ctx.database(), thing)) {
      if (!AttributeAccess.controls(ctx, thing, current)
          && current.getType().hasLocation()
          && current.hasFlag(Flag.KEY)) {
        viaGeneric(ctx, current, DbRef.HOME, null, 0);
      }
    }
  }

  /**
   * {@code process_sticky_dropto}: once nobody's left in a STICKY room with a dropto (no {@code
   * Dropper}: a hearer whose owner is connected), everything in it goes through the dropto, oldest
   * first.
   */
  static void stickyDropto(ExecutionContext ctx, MushObject loc, MushObject player) {
    Database db = ctx.database();
    if (!MushObject.isGood(loc) || !loc.getType().hasDropto() || !loc.hasFlag(Flag.STICKY)) {
      return;
    }
    DbRef dropto = Locations.dropto(loc);
    if (dropto.equals(DbRef.NOTHING) || dropto.equals(loc.getDbRef())) {
      return;
    }
    List<MushObject> contents = Locations.contents(db, loc);
    for (MushObject thing : contents) {
      if (isDropper(ctx, thing)) {
        return;
      }
    }
    // reverse_list: relink the contents oldest first, then send each through
    List<MushObject> reversed = new ArrayList<>(contents);
    Collections.reverse(reversed);
    DbRef head = DbRef.NOTHING;
    for (int i = reversed.size() - 1; i >= 0; i--) {
      reversed.get(i).setNext(head);
      head = reversed.get(i).getDbRef();
    }
    loc.setContents(head);
    for (MushObject thing : reversed) {
      sendDropto(ctx, thing, player);
    }
  }

  /**
   * {@code process_dropped_dropto}: a dropped STICKY thing goes home; else through the room's
   * dropto, unless the room is STICKY (it waits for the room to empty).
   */
  static void droppedDropto(ExecutionContext ctx, MushObject thing, MushObject player) {
    if (thing.hasFlag(Flag.STICKY)) {
      viaGeneric(ctx, thing, DbRef.HOME, player, 0);
      divest(ctx, thing);
      return;
    }
    MushObject loc = ctx.database().get(thing.getLocation());
    if (loc != null
        && loc.getType().hasDropto()
        && !Locations.dropto(loc).equals(DbRef.NOTHING)
        && !loc.hasFlag(Flag.STICKY)) {
      sendDropto(ctx, thing, player);
    }
  }

  /** {@code Dropper}: a hearer whose owner is a connected player. */
  private static boolean isDropper(ExecutionContext ctx, MushObject thing) {
    MushObject owner = ctx.database().get(thing.getOwner());
    return owner != null
        && owner.getType() == ObjectType.PLAYER
        && owner.hasFlag(Flag.CONNECTED)
        && Hearing.isHearer(ctx, thing);
  }

  /** {@code send_dropto}: through its location's dropto, or home if STICKY; then divest. */
  private static void sendDropto(ExecutionContext ctx, MushObject thing, MushObject player) {
    if (!thing.hasFlag(Flag.STICKY)) {
      MushObject loc = ctx.database().get(thing.getLocation());
      viaGeneric(ctx, thing, loc == null ? DbRef.NOTHING : Locations.dropto(loc), player, 0);
    } else {
      viaGeneric(ctx, thing, DbRef.HOME, player, 0);
    }
    divest(ctx, thing);
  }
}
