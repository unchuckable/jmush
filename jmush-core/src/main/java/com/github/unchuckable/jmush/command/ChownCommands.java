package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ownership: {@code set.c}'s {@code @chown} (objects and attributes) and {@code walkdb.c}'s {@code
 * @chownall} ({@code chown_all}). Quotas aren't honored ({@code quotas} is off by default), so only
 * the money moves.
 */
final class ChownCommands {

  static final int CHOWN_ONE = 1;
  static final int CHOWN_ALL = 2;
  static final int CHOWN_NOSTRIP = 4;

  /**
   * {@code stripped_flags}' default ({@code cf_init}): what a change of owner takes off, besides
   * CHOWN_OK. The directive itself isn't honored yet.
   */
  static final Set<Flag> STRIPPED_FLAGS =
      EnumSet.of(
          Flag.IMMORTAL,
          Flag.INHERIT,
          Flag.ROYALTY,
          Flag.WIZARD,
          Flag.BLIND,
          Flag.CONNECTED,
          Flag.GAGGED,
          Flag.HEAD,
          Flag.SLAVE,
          Flag.STAFF,
          Flag.STOP,
          Flag.SUSPECT,
          Flag.UNINSPECTED);

  private ChownCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    List<Switch> switches = List.of(new Switch("nostrip", 1, CommandAccess.WIZARD, CHOWN_NOSTRIP));
    int build = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST | CommandAccess.GBL_BUILD;
    return List.of(
        new CommandEntry(
            "@chown",
            switches,
            build,
            CHOWN_ONE,
            CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION,
            ChownCommands::chown),
        new CommandEntry(
            "@chownall",
            switches,
            CommandAccess.WIZARD | CommandAccess.GBL_BUILD,
            CHOWN_ALL,
            CallSequence.TWO_ARG | CallSequence.INTERP,
            ChownCommands::chownAll));
  }

  /** {@code Chown_Any}: the CHOWN_ANYTHING power, or Wizard. */
  private static boolean chownAny(Database db, MushObject x) {
    return x.hasPower(Power.CHOWN_ANYTHING) || AttributeAccess.isWizard(db, x);
  }

  /** {@code do_chown}: an {@code obj/attr}'s owner, else an object's. */
  static void chown(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    String name = call.arg1();
    String newOwner = call.arg2();
    Matching.Target target = Matching.parseAttrib(ctx, name);
    if (target != null && target.attribute() != null) {
      chownAttribute(ctx, player, target.thing(), target.attribute(), newOwner);
      return;
    }
    ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.THING);
    md.matchPossession();
    md.matchHere();
    md.matchExit();
    md.matchMe();
    if (chownAny(db, player)) {
      md.matchPlayer();
      md.matchAbsolute();
    }
    MushObject thing = md.result();
    if (md.isAmbiguous()) {
      Notify.notifyQuiet(ctx, player, "I don't know which you mean!");
      return;
    }
    if (thing == null) {
      Notify.notifyQuiet(ctx, player, "You don't have that!");
      return;
    }
    MushObject owner =
        newOwner.isEmpty() || NameMatching.stringCompare(db.text(), newOwner, "me")
            ? db.get(player.getOwner())
            : ObjectMatching.lookupPlayer(db, player, newOwner);
    int cost =
        switch (thing.getType()) {
          case ROOM -> db.config().digCost();
          case THING -> Money.deposit(db, thing.getPennies());
          case EXIT -> db.config().openCost();
          case PLAYER -> db.config().robotCost();
          default -> 1;
        };
    if (owner == null) {
      Notify.notifyQuiet(ctx, player, "I couldn't find that player.");
    } else if (thing.getType() == ObjectType.PLAYER && !AttributeAccess.isGod(player)) {
      Notify.notifyQuiet(ctx, player, "Players always own themselves.");
    } else if ((!AttributeAccess.controls(ctx, player, thing)
            && !chownAny(db, player)
            && !(thing.hasFlag(Flag.CHOWN_OK)
                && Locks.couldDoit(ctx, player, thing, BuiltinAttributes.LCHOWN)))
        || (thing.getType() == ObjectType.THING
            && !thing.getLocation().equals(player.getDbRef())
            && !chownAny(db, player))
        || (!AttributeAccess.controls(ctx, player, owner) && !chownAny(db, player))) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
    } else if (canPayFees(ctx, player, owner, cost)) {
      Money.payFor(db, owner, cost);
      MushObject oldOwner = db.get(thing.getOwner());
      if (oldOwner != null) {
        Money.payFor(db, oldOwner, -cost);
      }
      thing.setOwner(AttributeAccess.isGod(player) ? owner.getDbRef() : owner.getOwner());
      chownAttributes(thing);
      boolean noStrip = (call.key() & CHOWN_NOSTRIP) != 0;
      if (noStrip) {
        thing.removeFlag(Flag.CHOWN_OK);
        if (!AttributeAccess.isGod(player)) {
          thing.removeFlag(Flag.WIZARD);
        }
      } else {
        thing.removeFlag(Flag.CHOWN_OK);
        for (Flag flag : STRIPPED_FLAGS) {
          thing.removeFlag(flag);
        }
      }
      thing.addFlag(Flag.HALTED);
      // powers are only kept by God with /nostrip
      if (!noStrip || !AttributeAccess.isGod(player)) {
        thing.setPowers(Set.of());
      }
      db.queue().halt(db, DbRef.NOTHING, thing.getDbRef());
      if (!player.hasFlag(Flag.QUIET)) {
        Notify.notifyQuiet(ctx, player, "Owner changed.");
      }
    }
  }

  /** {@code do_chown}'s attribute branch. */
  private static void chownAttribute(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      String newOwner) {
    Database db = ctx.database();
    MushObject owner;
    if (newOwner.isEmpty()) {
      owner = db.get(thing.getOwner());
    } else if (NameMatching.stringCompare(db.text(), newOwner, "me")) {
      owner = db.get(player.getOwner());
    } else {
      owner = ObjectMatching.lookupPlayer(db, player, newOwner);
    }
    AttributeValue value = thing.getAttribute(attribute);
    if (value == null) {
      Notify.notifyQuiet(ctx, player, "Attribute not present on object.");
      return;
    }
    // atr_get_info: an unrecorded owner is the object's
    DbRef attributeOwner = value.owner() != null ? value.owner() : thing.getOwner();
    boolean locked = value.hasFlag(AttributeFlag.LOCK);
    boolean doIt = false;
    if (owner == null) {
      Notify.notifyQuiet(ctx, player, "I couldn't find that player.");
    } else if (AttributeAccess.isGod(thing) && !AttributeAccess.isGod(player)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
    } else if (AttributeAccess.isWizard(db, player)) {
      doIt = true;
    } else if (owner.getDbRef().equals(player.getOwner())) {
      // to me: only if I control the object and the value isn't locked
      if (!AttributeAccess.controls(ctx, player, thing) || locked) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      } else {
        doIt = true;
      }
    } else if (owner.getDbRef().equals(thing.getOwner())) {
      // to the object's owner: only if I own the value and it isn't locked
      if (!player.getOwner().equals(attributeOwner) || locked) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      } else {
        doIt = true;
      }
    } else {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
    }
    if (!doIt) {
      return;
    }
    // C checks Set_attr with the player as the object too
    if (!AttributeAccess.setAttr(ctx, player, player, attribute, value.flags())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    // atr_set_owner
    thing.setAttribute(
        attribute,
        AttributeValue.builder()
            .text(value.text())
            .flags(value.flags())
            .setterOwner(owner.getDbRef())
            .objectOwner(thing.getOwner())
            .build());
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Attribute owner changed.");
    }
  }

  /**
   * {@code atr_chown}: every value of {@code thing}'s whose owner isn't its new owner, unless
   * locked, now belongs to it.
   */
  static void chownAttributes(MushObject thing) {
    DbRef owner = thing.getOwner();
    List<Map.Entry<AttributeDefinition, AttributeValue>> values =
        new ArrayList<>(thing.getAttributes().entrySet());
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : values) {
      AttributeValue value = entry.getValue();
      DbRef valueOwner = value.owner() != null ? value.owner() : owner;
      if (!valueOwner.equals(owner) && !value.hasFlag(AttributeFlag.LOCK)) {
        thing.setAttribute(
            entry.getKey(),
            AttributeValue.builder()
                .text(value.text())
                .flags(value.flags())
                .setterOwner(owner)
                .objectOwner(owner)
                .build());
      }
    }
  }

  /**
   * {@code canpayfees(player, who, pennies, ...)}'s money check, with its messages (quotas aren't
   * honored).
   */
  static boolean canPayFees(ExecutionContext ctx, MushObject player, MushObject who, int cost) {
    Database db = ctx.database();
    if (Money.canPay(db, who, cost)) {
      return true;
    }
    String coins = db.config().moneyNamePlural();
    Notify.notify(
        ctx,
        player,
        player == who
            ? "Sorry, you don't have enough " + coins + "."
            : "Sorry, that player doesn't have enough " + coins + ".");
    return false;
  }

  /** {@code do_chownall}: everything {@code from} owns goes to {@code to} (default: the wizard). */
  static void chownAll(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    MushObject victim = matchPlayer(ctx, player, call.arg1());
    if (victim == null) {
      return;
    }
    MushObject recipient = player;
    if (call.arg2() != null && !call.arg2().isEmpty()) {
      recipient = matchPlayer(ctx, player, call.arg2());
      if (recipient == null) {
        return;
      }
    }
    int count = chownAll(ctx.database(), victim, recipient, player, call.key());
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, count + " objects @chowned.");
    }
  }

  /**
   * {@code init_match(..., TYPE_PLAYER); match_neighbor; match_absolute; match_player}, noisily.
   */
  private static MushObject matchPlayer(ExecutionContext ctx, MushObject player, String name) {
    ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.PLAYER);
    md.matchNeighbor();
    md.matchAbsolute();
    md.matchPlayer();
    MushObject found = md.result();
    if (found == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    return found;
  }

  /**
   * {@code chown_all(from, to, acting, key)}: every object {@code from}'s owner owns (players it
   * owns become their own) goes to {@code to}'s owner, flags stripped and HALTED; how many.
   */
  static int chownAll(Database db, MushObject from, MushObject to, MushObject acting, int key) {
    DbRef fromPlayer = from.getType() == ObjectType.PLAYER ? from.getDbRef() : from.getOwner();
    DbRef toPlayer = to.getType() == ObjectType.PLAYER ? to.getDbRef() : to.getOwner();
    boolean stripPowers = true;
    Set<Flag> stripped;
    if ((key & CHOWN_NOSTRIP) != 0) {
      if (AttributeAccess.isGod(acting)) {
        stripped = EnumSet.of(Flag.CHOWN_OK);
        stripPowers = false;
      } else {
        stripped = EnumSet.of(Flag.CHOWN_OK, Flag.WIZARD);
      }
    } else {
      stripped = EnumSet.copyOf(STRIPPED_FLAGS);
      stripped.add(Flag.CHOWN_OK);
    }
    int count = 0;
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null || !x.getOwner().equals(fromPlayer) || x.getOwner().equals(x.getDbRef())) {
        continue;
      }
      switch (x.getType()) {
        case PLAYER -> x.setOwner(x.getDbRef());
        case THING -> {
          // a GOING thing keeps its owner, but is stripped and counted all the same
          if (!x.hasFlag(Flag.GOING)) {
            x.setOwner(toPlayer);
          }
        }
        default -> x.setOwner(toPlayer);
      }
      for (Flag flag : stripped) {
        x.removeFlag(flag);
      }
      x.addFlag(Flag.HALTED);
      if (stripPowers) {
        x.setPowers(Set.of());
      }
      count++;
    }
    return count;
  }
}
