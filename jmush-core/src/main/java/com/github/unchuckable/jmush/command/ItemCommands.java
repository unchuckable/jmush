package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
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
 * things and money), {@code inventory}/{@code score} ({@code look.c}), {@code kill}/{@code slay}
 * ({@code rob.c}) and {@code use} ({@code set.c}).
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

  // --- kill / slay ---

  private static final int KILL_KILL = 1;
  private static final int KILL_SLAY = 2;

  /**
   * {@code do_kill}: {@code kill <player>[=<cost>]} pays between {@code kill_min_cost} and {@code
   * kill_max_cost} for a chance of cost in {@code kill_guarantee_cost}; {@code slay} (wizards)
   * always works and is free. Never a wizard, nothing in a HAVEN room (but for a wizard), nothing
   * that controls its location (unless one does too), nothing Unkillable. A killed thing's queue is
   * halted; the victim (its {@code Kill}/{@code OKill}/{@code AKill} done) goes home, its owner
   * insured for half the cost.
   */
  @MushCommand(
      name = "kill",
      perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = KILL_KILL,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  @MushCommand(
      name = "slay",
      perms = CommandAccess.WIZARD,
      key = KILL_SLAY,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  static void kill(
      ExecutionContext ctx, MushObject player, Database db, int key, String what, String costText) {
    ObjectMatching md = ObjectMatching.init(ctx, player, what, ObjectType.PLAYER);
    md.matchNeighbor();
    md.matchMe();
    md.matchHere();
    if (AttributeAccess.longFingers(db, player)) {
      md.matchPlayer();
      md.matchAbsolute();
    }
    MushObject victim = md.result();
    if (victim == null) {
      Notify.notify(
          ctx,
          player,
          md.isAmbiguous() ? "I don't know who you mean!" : "I don't see that player here.");
      return;
    }
    if (victim.getType() != ObjectType.PLAYER && victim.getType() != ObjectType.THING) {
      Notify.notify(ctx, player, "Sorry, you can only kill players and things.");
      return;
    }
    MushObject loc = db.get(victim.getLocation());
    if ((loc != null && loc.hasFlag(Flag.HAVEN) && !AttributeAccess.isWizard(db, player))
        || (loc != null
            && AttributeAccess.controls(ctx, victim, loc)
            && !AttributeAccess.controls(ctx, player, loc))
        || unkillable(db, victim)) {
      Notify.notify(ctx, player, "Sorry.");
      return;
    }
    int cost = CNumbers.atoi(costText);
    if (key == KILL_KILL) {
      cost = Math.min(Math.max(cost, db.config().killMinCost()), db.config().killMaxCost());
      if (!Money.payFor(db, player, cost)) {
        Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
        return;
      }
    } else {
      cost = 0;
    }
    int guarantee = db.config().killGuaranteeCost();
    // C draws random() % guarantee whenever the guarantee isn't 0, slaying included
    boolean lucky = guarantee != 0 && Math.floorMod(db.random().nextInt(), guarantee) < cost;
    if (!(lucky || key == KILL_SLAY) || AttributeAccess.isWizard(db, victim)) {
      Notify.notify(ctx, player, "Your murder attempt failed.");
      Notify.notifyWithCause(ctx, victim, player, player.getName() + " tried to kill you!");
      suspectBroadcast(ctx, player, victim, "tried to kill");
      return;
    }
    suspectBroadcast(ctx, player, victim, "killed");
    if (victim.getType() != ObjectType.PLAYER
        && db.queue().halt(db, DbRef.NOTHING, victim.getDbRef()) > 0
        && !victim.hasFlag(Flag.QUIET)) {
      MushObject owner = db.get(victim.getOwner());
      if (owner != null) {
        Notify.notify(ctx, owner, "Halted.");
      }
    }
    GameLog.at(db.config(), LogCategory.KILLING)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("victim", GameLog.object(victim))
        .addKeyValue("slay", key != KILL_KILL)
        .log("kill");
    Verbs.perform(
        ctx,
        player,
        victim,
        BuiltinAttributes.KILL,
        "You killed " + victim.getName() + "!",
        BuiltinAttributes.OKILL,
        "killed " + victim.getName() + "!",
        BuiltinAttributes.AKILL);
    Notify.notifyWithCause(ctx, victim, player, player.getName() + " killed you!");
    if (key == KILL_KILL) {
      cost /= 2; // the victim gets half
      MushObject owner = db.get(victim.getOwner());
      if (owner != null && owner.getPennies() < db.config().earnLimit()) {
        Notify.notify(
            ctx,
            victim,
            "Your insurance policy pays " + cost + " " + db.config().moneyNamePlural() + ".");
        Money.giveTo(db, owner, cost);
      } else {
        Notify.notify(ctx, victim, "Your insurance policy has been revoked.");
      }
    }
    Movement.viaGeneric(ctx, victim, DbRef.HOME, null, 0);
    Movement.divest(ctx, victim);
  }

  /** {@code Unkillable}: the unkillable power, or Immortal. */
  private static boolean unkillable(Database db, MushObject x) {
    if (x.hasPower(Power.UNKILLABLE) || x.hasFlag(Flag.IMMORTAL)) {
      return true;
    }
    MushObject owner = db.get(x.getOwner());
    return owner != null && owner.hasFlag(Flag.IMMORTAL) && AttributeAccess.inherits(db, x);
  }

  /** A SUSPECT killer's deed, told to the wizards ({@code [Suspect] ...}). */
  private static void suspectBroadcast(
      ExecutionContext ctx, MushObject player, MushObject victim, String deed) {
    if (!player.hasFlag(Flag.SUSPECT)) {
      return;
    }
    Database db = ctx.database();
    String victimText = victim.getName() + "(#" + victim.getDbRef().number() + ").";
    MushObject owner = db.get(player.getOwner());
    String message =
        player.getOwner().equals(player.getDbRef()) || owner == null
            ? "[Suspect] " + player.getName() + " " + deed + " " + victimText
            : "[Suspect] "
                + owner.getName()
                + " <via "
                + player.getName()
                + "(#"
                + player.getDbRef().number()
                + ")> "
                + deed
                + " "
                + victimText;
    Notify.rawBroadcast(ctx, Flag.WIZARD, message);
  }

  // --- use ---

  /**
   * {@code do_use}: past its UseLock ({@code UFail}/{@code OUFail}/{@code AUFail} otherwise), a
   * thing with any of {@code Use}/{@code OUse}/{@code AUse} is used.
   */
  @MushCommand(
      name = "use",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_INTERP,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  static void use(ExecutionContext ctx, MushObject player, Database db, String object) {
    ObjectMatching md = ObjectMatching.init(ctx, player, object, null);
    md.matchNeighbor();
    md.matchPossession();
    if (AttributeAccess.isWizard(db, player)) {
      md.matchAbsolute();
      md.matchPlayer();
    }
    md.matchMe();
    md.matchHere();
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notifyQuiet(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
      return;
    }
    if (!ctx.couldDoit(player, thing, BuiltinAttributes.LUSE)) {
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.UFAIL,
          "You can't figure out how to use that.",
          BuiltinAttributes.OUFAIL,
          null,
          BuiltinAttributes.AUFAIL);
      return;
    }
    boolean doit =
        !AttributeAccess.getInherited(db, thing, BuiltinAttributes.USE).text().isEmpty()
            || !AttributeAccess.getInherited(db, thing, BuiltinAttributes.OUSE).text().isEmpty()
            || !AttributeAccess.getInherited(db, thing, BuiltinAttributes.AUSE).text().isEmpty();
    if (doit) {
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.USE,
          "You use " + thing.getName(),
          BuiltinAttributes.OUSE,
          "uses " + thing.getName(),
          BuiltinAttributes.AUSE);
    } else {
      Notify.notifyQuiet(ctx, player, "You can't figure out how to use that.");
    }
  }
}
