package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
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
import com.github.unchuckable.jmush.model.Quotas;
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
 * Ownership: {@code set.c}'s {@code @chown} (objects and attributes) and {@code @chzone} (which
 * strips like it), and {@code walkdb.c}'s {@code @chownall} ({@code chown_all}). Quotas aren't
 * honored ({@code quotas} is off by default), so only the money moves.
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

  /** {@code Chown_Any}: the CHOWN_ANYTHING power, or Wizard. */
  private static boolean chownAny(Database db, MushObject x) {
    return x.hasPower(Power.CHOWN_ANYTHING) || AttributeAccess.isWizard(db, x);
  }

  /** {@code do_chown}: an {@code obj/attr}'s owner, else an object's. */
  @MushCommand(
      name = "@chown",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST | CommandAccess.GBL_BUILD,
      key = CHOWN_ONE,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION,
      switches =
          @CommandSwitch(
              name = "nostrip",
              minLength = 1,
              perms = CommandAccess.WIZARD,
              key = CHOWN_NOSTRIP))
  static void chown(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String newOwner) {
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
    int quota = Quotas.cost(db, thing.getType());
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
    } else if (canPayFees(ctx, player, owner, cost, quota, thing.getType())) {
      Money.payFees(db, owner, cost, quota, thing.getType());
      MushObject oldOwner = db.get(thing.getOwner());
      if (oldOwner != null) {
        Money.payFees(db, oldOwner, -cost, -quota, thing.getType());
      }
      thing.setOwner(AttributeAccess.isGod(player) ? owner.getDbRef() : owner.getOwner());
      chownAttributes(thing);
      boolean noStrip = (key & CHOWN_NOSTRIP) != 0;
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
   * {@code canpayfees(player, who, pennies, quota, objtype)}: whether {@code who} can pay {@code
   * pennies} and (with {@code quotas} on) {@code quota} of its {@code type}'s quota, telling {@code
   * player} why not.
   */
  static boolean canPayFees(
      ExecutionContext ctx,
      MushObject player,
      MushObject who,
      int pennies,
      int quota,
      ObjectType type) {
    Database db = ctx.database();
    if (!Money.canPay(db, who, pennies)) {
      String coins = db.config().moneyNamePlural();
      Notify.notify(
          ctx,
          player,
          player == who
              ? "Sorry, you don't have enough " + coins + "."
              : "Sorry, that player doesn't have enough " + coins + ".");
      return false;
    }
    if (db.config().quotas() && !Quotas.canPay(db, player, who, quota, type)) {
      Notify.notify(
          ctx,
          player,
          player == who
              ? "Sorry, your building contract has run out."
              : "Sorry, that player's building contract has run out.");
      return false;
    }
    return true;
  }

  /** {@code do_chownall}: everything {@code from} owns goes to {@code to} (default: the wizard). */
  @MushCommand(
      name = "@chownall",
      perms = CommandAccess.WIZARD | CommandAccess.GBL_BUILD,
      key = CHOWN_ALL,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches =
          @CommandSwitch(
              name = "nostrip",
              minLength = 1,
              perms = CommandAccess.WIZARD,
              key = CHOWN_NOSTRIP))
  static void chownAll(
      ExecutionContext ctx, MushObject player, Database db, int key, String from, String to) {
    MushObject victim = matchPlayer(ctx, player, from);
    if (victim == null) {
      return;
    }
    MushObject recipient = player;
    if (to != null && !to.isEmpty()) {
      recipient = matchPlayer(ctx, player, to);
      if (recipient == null) {
        return;
      }
    }
    int count = chownAll(db, victim, recipient, player, key);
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
    int[] quota = new int[Quotas.SLOTS];
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null || !x.getOwner().equals(fromPlayer) || x.getOwner().equals(x.getDbRef())) {
        continue;
      }
      switch (x.getType()) {
        case PLAYER -> {
          x.setOwner(x.getDbRef());
          quota[Quotas.PLAYER] += db.config().playerQuota();
        }
        case THING -> {
          // a GOING thing keeps its owner (and its quota), but is stripped and counted all the same
          if (!x.hasFlag(Flag.GOING)) {
            x.setOwner(toPlayer);
            quota[Quotas.THING] += db.config().thingQuota();
          }
        }
        case ROOM -> {
          x.setOwner(toPlayer);
          quota[Quotas.ROOM] += db.config().roomQuota();
        }
        case EXIT -> {
          x.setOwner(toPlayer);
          quota[Quotas.EXIT] += db.config().exitQuota();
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
    MushObject toObject = db.get(toPlayer);
    MushObject fromObject = db.get(fromPlayer);
    ObjectType[] order = {ObjectType.PLAYER, ObjectType.ROOM, ObjectType.EXIT, ObjectType.THING};
    for (ObjectType type : order) {
      int q = quota[Quotas.slot(type)];
      if (toObject != null) {
        Money.payFees(db, toObject, 0, q, type);
      }
      if (fromObject != null) {
        Money.payFees(db, fromObject, 0, -q, type);
      }
    }
    return count;
  }

  // --- @chzone ---

  private static final int CHZONE_NOSTRIP = 1;

  /**
   * {@code do_chzone}: {@code @chzone <object>=<zone>} ({@code none} or nothing clears it). Zones
   * are things or rooms, and only rooms take room zones. One needs to be a wizard, control the
   * object, pass its zone's ControlLock (players) or share its owner -- and control or share the
   * owner of the new zone. Like {@code @chown}, everything but a player is stripped of its flags
   * and powers ({@code /nostrip}: wizards only keep theirs for God).
   */
  @MushCommand(
      name = "@chzone",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST | CommandAccess.GBL_BUILD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches =
          @CommandSwitch(
              name = "nostrip",
              minLength = 1,
              key = CHZONE_NOSTRIP,
              perms = CommandAccess.WIZARD))
  static void chzone(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String newObj) {
    if (!db.config().haveZones()) {
      Notify.notify(ctx, player, "Zones disabled.");
      return;
    }
    MushObject thing = noisyMatch(ctx, name);
    if (thing == null) {
      return;
    }
    MushObject zone = null;
    if (!newObj.isEmpty() && !CLocale.equalsIgnoreCase(newObj, "none")) {
      zone = noisyMatch(ctx, newObj);
      if (zone == null) {
        return;
      }
      if (zone.getType() != ObjectType.THING && zone.getType() != ObjectType.ROOM) {
        Notify.notify(ctx, player, "Invalid zone object type.");
        return;
      }
    }
    boolean wizard = AttributeAccess.isWizard(db, player);
    if (!wizard
        && !AttributeAccess.controls(ctx, player, thing)
        && !AttributeAccess.checkZoneForPlayer(ctx, player, thing)
        && !player.getOwner().equals(thing.getOwner())) {
      Notify.notify(ctx, player, "You don't have the power to shift reality.");
      return;
    }
    if (zone != null
        && !wizard
        && !AttributeAccess.controls(ctx, player, zone)
        && !player.getOwner().equals(zone.getOwner())) {
      Notify.notify(ctx, player, "You cannot move that object to that zone.");
      return;
    }
    if (zone != null && zone.getType() == ObjectType.ROOM && thing.getType() != ObjectType.ROOM) {
      Notify.notify(ctx, player, "Only rooms may have parent rooms.");
      return;
    }
    thing.setZone(zone == null ? DbRef.NOTHING : zone.getDbRef());
    if (thing.getType() != ObjectType.PLAYER) {
      // players keep their flags and powers: resetting them would be too inconvenient
      boolean noStrip = (key & CHZONE_NOSTRIP) != 0;
      boolean god = AttributeAccess.isGod(player);
      if (noStrip) {
        if (!god) {
          thing.removeFlag(Flag.WIZARD);
        }
      } else {
        for (Flag flag : STRIPPED_FLAGS) {
          thing.removeFlag(flag);
        }
      }
      if (!noStrip || !god) {
        thing.setPowers(Set.of());
      }
    }
    Notify.notify(ctx, player, "Zone changed.");
  }

  /** {@code init_match(player, name, NOTYPE); match_everything(0); noisy_match_result()}. */
  private static MushObject noisyMatch(ExecutionContext ctx, String name) {
    MushObject player = ctx.getExecutor();
    ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
    md.matchEverything(EnumSet.noneOf(ObjectMatching.Option.class));
    MushObject found = md.result();
    if (found == null) {
      Notify.notifyQuiet(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    return found;
  }
}
