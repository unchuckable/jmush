package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.List;

/**
 * Carrying things: {@code get} and {@code drop} ({@code move.c}), {@code give} ({@code rob.c}:
 * things and money) and {@code inventory}/{@code score} ({@code look.c}).
 */
final class ItemCommands {

  private static final int GET_QUIET = 1;
  private static final int DROP_QUIET = 1;
  private static final int GIVE_QUIET = 64;

  /** {@code ANSI_NORMAL}, which {@code inventory} puts after each exit name. */
  private static final String ANSI_NORMAL = Ansi.ESC + "[0m";

  private ItemCommands() {
    // static helpers, do not instantiate
  }

  // --- get ---

  /**
   * {@code do_get}: a neighbor or an exit here (anything by dbref with long fingers), else {@code
   * box's thing} from a container; things past their lock ({@code Succ}/{@code Fail}), exits one
   * controls (or whose room one controls) onto one's own exit list.
   */
  @MushCommand(
      name = "get",
      perms = CommandAccess.LOCATION | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = GET_QUIET))
  static void get(ExecutionContext ctx, MushObject player, Database db, int key, String what) {
    MushObject playerLoc = db.get(player.getLocation());
    if (!MushObject.isGood(playerLoc)) {
      return;
    }
    if (playerLoc.getType() != ObjectType.ROOM
        && !MoveCommands.isEnterOk(playerLoc)
        && !AttributeAccess.controls(ctx, player, playerLoc)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    ObjectMatching md = ObjectMatching.initCheckKeys(ctx, player, what, ObjectType.THING);
    md.matchNeighbor();
    md.matchExit();
    if (AttributeAccess.longFingers(db, player)) {
      md.matchAbsolute();
    }
    DbRef found = MoveCommands.status(md);
    if (!MushObject.isGood(db.get(found))) {
      found =
          MoveCommands.matchStatus(
              ctx, player, MoveCommands.matchPossessed(ctx, player, player, what, found, true));
    }
    MushObject thing = db.get(found);
    if (!MushObject.isGood(thing)) {
      return;
    }
    switch (thing.getType()) {
      case PLAYER, THING -> getThing(ctx, player, thing, (key & GET_QUIET) != 0);
      case EXIT -> {
        if (thing.getExits().equals(player.getDbRef())) {
          Notify.notify(ctx, player, "You already have that!");
          return;
        }
        if (!AttributeAccess.controls(ctx, player, thing)
            && !AttributeAccess.controls(ctx, player, playerLoc)) {
          Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
          return;
        }
        Locations.moveExit(db, thing, player);
        if (!player.hasFlag(Flag.QUIET)) {
          Notify.notify(ctx, player, "Exit taken.");
        }
      }
      default -> Notify.notify(ctx, player, "You can't take that!");
    }
  }

  private static void getThing(
      ExecutionContext ctx, MushObject player, MushObject thing, boolean quietSwitch) {
    Database db = ctx.database();
    DbRef thingLoc = thing.getLocation();
    if (thingLoc.equals(player.getDbRef())) {
      Notify.notify(ctx, player, "You already have that!");
      return;
    }
    boolean quiet = quietSwitch && AttributeAccess.controls(ctx, player, thing);
    if (thing == player) {
      Notify.notify(ctx, player, "You cannot get yourself!");
    } else if (Locks.couldDoit(ctx, player, thing, BuiltinAttributes.LOCK)) {
      if (!thingLoc.equals(player.getLocation())) {
        MushObject holder = db.get(thingLoc);
        if (holder != null) {
          Notify.notify(ctx, holder, thing.getName() + " was taken from you.");
        }
      }
      Movement.viaGeneric(ctx, thing, player.getDbRef(), player, 0);
      Notify.notify(ctx, thing, "Taken.");
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.SUCC,
          "Taken.",
          quiet ? null : BuiltinAttributes.OSUCC,
          null,
          quiet ? null : BuiltinAttributes.ASUCC);
    } else {
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.FAIL,
          thingLoc.equals(player.getLocation())
              ? "You can't pick that up."
              : "You can't take that from there.",
          quiet ? null : BuiltinAttributes.OFAIL,
          null,
          quiet ? null : BuiltinAttributes.AFAIL);
    }
  }

  // --- drop ---

  /**
   * {@code do_drop}: something carried (anything, for a wizard) past its DropLock ({@code
   * Drop}/{@code Dfail}), then the room's dropto; or a carried exit into a room one controls.
   */
  @MushCommand(
      name = "drop",
      perms =
          CommandAccess.NO_SLAVE
              | CommandAccess.CONTENTS
              | CommandAccess.LOCATION
              | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = DROP_QUIET))
  static void drop(ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    MushObject loc = db.get(player.getLocation());
    if (!MushObject.isGood(loc)) {
      return;
    }
    ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.THING);
    md.matchPossession();
    md.matchCarriedExit();
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? "I don't know which you mean!" : "You don't have that!");
      return;
    }
    boolean wizard = AttributeAccess.isWizard(db, player);
    switch (thing.getType()) {
      case THING, PLAYER -> {
        if ((!thing.getLocation().equals(player.getDbRef()) && !wizard)
            || !Locks.couldDoit(ctx, player, thing, BuiltinAttributes.LDROP)) {
          Verbs.perform(
              ctx,
              player,
              thing,
              BuiltinAttributes.DFAIL,
              "You can't drop that.",
              BuiltinAttributes.ODFAIL,
              null,
              BuiltinAttributes.ADFAIL);
          return;
        }
        Movement.viaGeneric(ctx, thing, player.getLocation(), player, 0);
        Notify.notify(ctx, thing, "Dropped.");
        boolean quiet = (key & DROP_QUIET) != 0 && AttributeAccess.controls(ctx, player, thing);
        Verbs.perform(
            ctx,
            player,
            thing,
            BuiltinAttributes.DROP,
            "Dropped.",
            quiet ? null : BuiltinAttributes.ODROP,
            "dropped " + thing.getName() + ".",
            quiet ? null : BuiltinAttributes.ADROP);
        Movement.droppedDropto(ctx, thing, player);
      }
      case EXIT -> {
        if (!thing.getExits().equals(player.getDbRef()) && !wizard) {
          Notify.notify(ctx, player, "You can't drop that.");
          return;
        }
        if (!AttributeAccess.controls(ctx, player, loc)) {
          Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
          return;
        }
        Locations.moveExit(db, thing, loc);
        if (!player.hasFlag(Flag.QUIET)) {
          Notify.notify(ctx, player, "Exit dropped.");
        }
      }
      default -> Notify.notify(ctx, player, "You can't drop that.");
    }
  }

  // --- give ---

  /**
   * {@code do_give}: {@code give <who>=<thing>} or {@code =<amount>}, to a neighbor, something
   * carried or oneself (anyone, with long fingers) -- never an exit or a guest.
   */
  @MushCommand(
      name = "give",
      perms = CommandAccess.LOCATION | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches =
          @CommandSwitch(
              name = "quiet",
              minLength = 1,
              key = GIVE_QUIET,
              perms = CommandAccess.WIZARD))
  static void give(
      ExecutionContext ctx, MushObject player, Database db, int key, String who, String amount) {
    ObjectMatching md = ObjectMatching.init(ctx, player, who, ObjectType.PLAYER);
    md.matchNeighbor();
    md.matchPossession();
    md.matchMe();
    if (AttributeAccess.longFingers(db, player)) {
      md.matchPlayer();
      md.matchAbsolute();
    }
    MushObject recipient = md.result();
    if (recipient == null) {
      Notify.notify(ctx, player, md.isAmbiguous() ? "I don't know who you mean!" : "Give to whom?");
      return;
    }
    if (recipient.getType() == ObjectType.EXIT) {
      Notify.notify(ctx, player, "You can't give anything to an exit.");
      return;
    }
    if (recipient.hasPower(Power.GUEST)) {
      Notify.notify(ctx, player, "You can't give anything to a Guest.");
      return;
    }
    if (CNumbers.isNumber(amount)) {
      giveMoney(ctx, player, recipient, key, CNumbers.atoi(amount));
    } else {
      giveThing(ctx, player, recipient, key, amount);
    }
  }

  /** {@code give_thing}: past the thing's GiveLock and the recipient's ReceiveLock. */
  private static void giveThing(
      ExecutionContext ctx, MushObject giver, MushObject recipient, int key, String what) {
    ObjectMatching md = ObjectMatching.init(ctx, giver, what, ObjectType.THING);
    md.matchPossession();
    md.matchMe();
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notify(
          ctx, giver, md.isAmbiguous() ? "I don't know which you mean!" : "You don't have that!");
      return;
    }
    if (thing == giver) {
      Notify.notify(ctx, giver, "You can't give yourself away!");
      return;
    }
    if ((thing.getType() != ObjectType.THING && thing.getType() != ObjectType.PLAYER)
        || !(MoveCommands.isEnterOk(recipient)
            || AttributeAccess.controls(ctx, giver, recipient))) {
      Notify.notify(ctx, giver, Matching.NOPERM_MESSAGE);
      return;
    }
    if (!Locks.couldDoit(ctx, giver, thing, BuiltinAttributes.LGIVE)) {
      Verbs.perform(
          ctx,
          giver,
          thing,
          BuiltinAttributes.GFAIL,
          "You can't give " + thing.getName() + " away.",
          BuiltinAttributes.OGFAIL,
          null,
          BuiltinAttributes.AGFAIL);
      return;
    }
    if (!Locks.couldDoit(ctx, thing, recipient, BuiltinAttributes.LRECEIVE)) {
      Verbs.perform(
          ctx,
          giver,
          recipient,
          BuiltinAttributes.RFAIL,
          recipient.getName() + " doesn't want " + thing.getName() + ".",
          BuiltinAttributes.ORFAIL,
          null,
          BuiltinAttributes.ARFAIL);
      return;
    }
    Movement.viaGeneric(ctx, thing, recipient.getDbRef(), giver, 0);
    Movement.divest(ctx, thing);
    if ((key & GIVE_QUIET) == 0) {
      Notify.notifyWithCause(
          ctx, recipient, giver, giver.getName() + " gave you " + thing.getName() + ".");
      Notify.notify(ctx, giver, "Given.");
      Notify.notifyWithCause(
          ctx, thing, giver, giver.getName() + " gave you to " + recipient.getName() + ".");
    }
    Verbs.perform(
        ctx,
        giver,
        thing,
        BuiltinAttributes.DROP,
        null,
        BuiltinAttributes.ODROP,
        null,
        BuiltinAttributes.ADROP);
    Verbs.perform(
        ctx,
        recipient,
        thing,
        BuiltinAttributes.SUCC,
        null,
        BuiltinAttributes.OSUCC,
        null,
        BuiltinAttributes.ASUCC);
  }

  /**
   * {@code give_money}: a thing takes its {@code Cost} and gives change (less is refunded, a
   * negative cost keeps the money); a player at most up to {@code earn_limit}. Wizards skip the
   * limit and ReceiveLock, and with {@code Steal} a negative amount takes money.
   */
  private static void giveMoney(
      ExecutionContext ctx, MushObject giver, MushObject recipient, int key, int amount) {
    Database db = ctx.database();
    String many = db.config().moneyNamePlural();
    String one = db.config().moneyNameSingular();
    boolean wizard = AttributeAccess.isWizard(db, giver);
    if (amount < 0 && !(giver.hasPower(Power.STEAL_MONEY) || wizard)) {
      Notify.notify(ctx, giver, "You look through your pockets. Nope, no negative " + many + ".");
      return;
    }
    if (amount == 0) {
      Notify.notify(ctx, giver, "You must specify a positive number of " + many + ".");
      return;
    }
    if (!wizard) {
      if (recipient.getType() == ObjectType.PLAYER
          && recipient.getPennies() + amount > db.config().earnLimit()) {
        Notify.notify(ctx, giver, "That player doesn't need that many " + many + "!");
        return;
      }
      if (!Locks.couldDoit(ctx, giver, recipient, BuiltinAttributes.LRECEIVE)) {
        Notify.notify(ctx, giver, recipient.getName() + " won't take your money.");
        return;
      }
    }
    if (!Money.payFor(db, giver, amount)) {
      Notify.notify(ctx, giver, "You don't have that many " + many + " to give!");
      return;
    }
    int cost;
    if (recipient.getType() == ObjectType.THING) {
      cost =
          CNumbers.atoi(AttributeAccess.getInherited(db, recipient, BuiltinAttributes.COST).text());
      if (amount < cost) {
        Notify.notify(ctx, giver, "Feeling poor today?");
        Money.giveTo(db, giver, amount);
        return;
      }
      if (cost < 0) {
        return;
      }
    } else {
      cost = amount;
    }
    if ((key & GIVE_QUIET) == 0) {
      if (amount == 1) {
        Notify.notify(ctx, giver, "You give a " + one + " to " + recipient.getName() + ".");
        Notify.notifyWithCause(
            ctx, recipient, giver, giver.getName() + " gives you a " + one + ".");
      } else {
        Notify.notify(
            ctx, giver, "You give " + amount + " " + many + " to " + recipient.getName() + ".");
        Notify.notifyWithCause(
            ctx, recipient, giver, giver.getName() + " gives you " + amount + " " + many + ".");
      }
    }
    if (amount - cost == 1) {
      Notify.notify(ctx, giver, "You get 1 " + one + " in change.");
      Money.giveTo(db, giver, 1);
    } else if (amount != cost) {
      Notify.notify(ctx, giver, "You get " + (amount - cost) + " " + many + " in change.");
      Money.giveTo(db, giver, amount - cost);
    }
    Money.giveTo(db, recipient, cost);
    Verbs.perform(
        ctx,
        giver,
        recipient,
        BuiltinAttributes.PAY,
        null,
        BuiltinAttributes.OPAY,
        null,
        BuiltinAttributes.APAY);
  }

  // --- inventory, score ---

  /** {@code do_inventory}: what one carries, one's exits (first names), and {@code score}. */
  @MushCommand(name = "inventory", callSequence = CallSequence.NO_ARGS)
  static void inventory(ExecutionContext ctx, MushObject player, Database db) {
    List<MushObject> contents = Locations.contents(db, player);
    if (contents.isEmpty()) {
      Notify.notify(ctx, player, "You aren't carrying anything.");
    } else {
      Notify.notify(ctx, player, "You are carrying:");
      for (MushObject thing : contents) {
        Notify.notify(ctx, player, Looking.unparseObject(ctx, player, thing.getDbRef(), true));
      }
    }
    List<MushObject> exits = Locations.exits(db, player);
    if (!exits.isEmpty()) {
      Notify.notify(ctx, player, "Exits:");
      StringBuilder line = new StringBuilder();
      for (MushObject exit : exits) {
        String name = exit.getName();
        int semicolon = name.indexOf(';');
        line.append(semicolon < 0 ? name : name.substring(0, semicolon))
            .append(ANSI_NORMAL)
            .append("  ");
      }
      Notify.notify(ctx, player, Lbuf.cap(line.toString()));
    }
    score(ctx, player, db);
  }

  /** {@code do_score}: one's money. */
  @MushCommand(name = "score", callSequence = CallSequence.NO_ARGS)
  static void score(ExecutionContext ctx, MushObject player, Database db) {
    int pennies = player.getPennies();
    Notify.notify(
        ctx,
        player,
        "You have "
            + pennies
            + " "
            + (pennies == 1 ? db.config().moneyNameSingular() : db.config().moneyNamePlural())
            + ".");
  }
}
