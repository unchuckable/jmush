package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.List;

/**
 * {@code create.c}'s {@code @destroy} and {@code object.c}'s {@code @dbck}. {@code @destroy} marks
 * an object GOING -- the next {@code @dbck}, by hand or every {@code check_interval} seconds,
 * really destroys it ({@link Destruction}) -- unless {@code /instant}, or {@code instant_recycle}
 * and the thing or its owner is DESTROY_OK.
 */
final class DestroyCommands {

  static final int DEST_ONE = 1;
  static final int DEST_OVERRIDE = 4;
  static final int DEST_INSTANT = 8;

  private DestroyCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    return List.of(
        new CommandEntry(
            "@destroy",
            List.of(
                Switch.of("instant", 4, DEST_INSTANT | Switch.MULTIPLE),
                Switch.of("override", 8, DEST_OVERRIDE | Switch.MULTIPLE)),
            CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST | CommandAccess.GBL_BUILD,
            DEST_ONE,
            CallSequence.ONE_ARG | CallSequence.INTERP | CallSequence.FUNCTION,
            DestroyCommands::destroy),
        new CommandEntry(
            "@dbck",
            List.of(),
            CommandAccess.WIZARD,
            0,
            CallSequence.NO_ARGS,
            call -> Destruction.dbck(call.ctx(), call.player())));
  }

  /** {@code destroyable}: not a special object -- the homes and rooms the config names, #0, God. */
  private static boolean destroyable(Database db, MushObject victim) {
    int n = victim.getDbRef().number();
    return n != db.config().defaultHome()
        && !victim.getDbRef().equals(Players.startHome(db))
        && n != db.config().playerStartingRoom()
        && n != db.config().masterRoom()
        && n != 0
        && !AttributeAccess.isGod(victim);
  }

  /** {@code do_destroy}. */
  static void destroy(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    String what = call.arg1();
    // match_controlled_quiet: anything you control
    ObjectMatching md = ObjectMatching.init(ctx, player, what, null);
    md.matchEverything(ObjectMatching.EXIT_PARENTS);
    MushObject thing = md.result();
    boolean ambiguous = md.isAmbiguous();
    boolean noPermission = false;
    if (MushObject.isGood(thing) && !AttributeAccess.controls(ctx, player, thing)) {
      thing = null;
    }
    // the exits of a location you control
    if (thing == null && !ambiguous) {
      MushObject location = db.get(player.getLocation());
      if (location != null && AttributeAccess.controls(ctx, player, location)) {
        ObjectMatching exits = ObjectMatching.init(ctx, player, what, ObjectType.EXIT);
        exits.matchExit();
        thing = exits.lastResult();
      }
    }
    // DESTROY_OK things you carry
    if (thing == null && !ambiguous) {
      ObjectMatching held = ObjectMatching.init(ctx, player, what, ObjectType.THING);
      held.matchPossession();
      thing = held.lastResult();
      if (thing != null
          && !(thing.getType() == ObjectType.THING && thing.hasFlag(Flag.DESTROY_OK))) {
        thing = null;
        noPermission = true;
      }
    }
    // match_status
    if (thing == null) {
      Notify.notify(
          ctx,
          player,
          ambiguous
              ? Matching.AMBIGUOUS_MESSAGE
              : noPermission ? Matching.NOPERM_MESSAGE : Matching.NOMATCH_MESSAGE);
      return;
    }
    boolean destroyOk = thing.getType() == ObjectType.THING && thing.hasFlag(Flag.DESTROY_OK);
    if (safe(db, thing, player) && (call.key() & DEST_OVERRIDE) == 0 && !destroyOk) {
      Notify.notifyQuiet(
          ctx, player, "Sorry, that object is protected.  Use @destroy/override to destroy it.");
      return;
    }
    if (!destroyable(db, thing)) {
      Notify.notifyQuiet(ctx, player, "You can't destroy that!");
      return;
    }
    String typeName;
    switch (thing.getType()) {
      case EXIT -> {
        typeName = "exit";
        MushObject source = db.get(thing.getExits());
        if (source != null
            && !thing.getExits().equals(player.getLocation())
            && source != player
            && !AttributeAccess.isWizard(db, player)) {
          Notify.notifyQuiet(ctx, player, "You can not destroy exits in another room.");
          return;
        }
      }
      case PLAYER -> {
        typeName = "player";
        if (!AttributeAccess.isWizard(db, player)) {
          Notify.notifyQuiet(ctx, player, "Sorry, no suicide allowed.");
          return;
        }
        if (AttributeAccess.isWizard(db, thing)) {
          Notify.notifyQuiet(ctx, player, "Even you can't do that!");
          return;
        }
      }
      case ROOM -> typeName = "room";
      case THING -> typeName = "thing";
      case GARBAGE -> typeName = "garbage";
      default -> typeName = "weird object";
    }
    boolean instant = (call.key() & DEST_INSTANT) != 0;
    if (thing.hasFlag(Flag.GOING) && !(instant && thing.getType() != ObjectType.GARBAGE)) {
      Notify.notifyQuiet(ctx, player, "That " + typeName + " has already been destroyed.");
      return;
    }
    MushObject owner = db.get(thing.getOwner());
    if (instant
        || (db.config().instantRecycle()
            && (thing.hasFlag(Flag.DESTROY_OK)
                || (owner != null && owner.hasFlag(Flag.DESTROY_OK))))) {
      switch (thing.getType()) {
        case EXIT -> Destruction.destroyExit(ctx, thing);
        case PLAYER -> {
          setDestroyer(thing, player);
          Destruction.destroyPlayer(ctx, thing);
        }
        case ROOM -> {
          Destruction.emptyObject(ctx, thing);
          Destruction.destroyObject(ctx, thing);
        }
        case THING -> Destruction.destroyThing(ctx, thing);
        default -> Notify.notify(ctx, player, "Weird object type cannot be destroyed.");
      }
      return;
    }
    if (thing.getType() != ObjectType.ROOM) {
      Notify.notify(ctx, player, "The " + typeName + " shakes and begins to crumble.");
    } else {
      Notify.notifyCheck(
          ctx,
          thing,
          player,
          "The room shakes and begins to crumble.",
          Notify.ME_ALL | Notify.NBR_EXITS | Notify.F_UP | Notify.F_CONTENTS);
    }
    if (owner != null && !thing.hasFlag(Flag.QUIET) && !owner.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(
          ctx,
          owner,
          "You will be rewarded shortly for "
              + thing.getName()
              + "(#"
              + thing.getDbRef().number()
              + ").");
    }
    if (!thing.getOwner().equals(player.getDbRef()) && !player.hasFlag(Flag.QUIET)) {
      String ownerName = owner == null ? "" : owner.getName();
      // safe_sb_str: an SBUF
      if (ownerName.length() > 63) {
        ownerName = ownerName.substring(0, 63);
      }
      Notify.notifyQuiet(
          ctx,
          player,
          "Destroyed. "
              + ownerName
              + "'s "
              + thing.getName()
              + "(#"
              + thing.getDbRef().number()
              + ")");
    }
    if (thing.getType() == ObjectType.PLAYER) {
      setDestroyer(thing, player);
    }
    thing.addFlag(Flag.GOING);
  }

  /** {@code atr_add_raw(thing, A_DESTROYER, "<player>")}. */
  private static void setDestroyer(MushObject thing, MushObject player) {
    thing.setAttribute(
        BuiltinAttributes.DESTROYER, AttributeValue.of(String.valueOf(player.getDbRef().number())));
  }

  /** {@code Safe(x, p)}: a player, SAFE, or -- with {@code unowned_safe} -- not {@code p}'s. */
  private static boolean safe(Database db, MushObject x, MushObject p) {
    return x.getType() == ObjectType.PLAYER
        || x.hasFlag(Flag.SAFE)
        || (db.config().unownedSafe() && !x.getOwner().equals(p.getOwner()));
  }
}
