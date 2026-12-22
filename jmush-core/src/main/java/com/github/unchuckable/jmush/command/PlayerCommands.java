package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.LoginData;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Optional;
import java.util.Set;

/**
 * Players and their powers: {@code @pcreate} and {@code @robot} ({@code create.c}), {@code
 * @password} and {@code @last} ({@code player.c}), {@code @alias} ({@code set.c}) and {@code
 * @power} ({@code set.c}/{@code powers.c}).
 */
final class PlayerCommands {

  private static final int PCRE_PLAYER = 1;
  private static final int PCRE_ROBOT = 2;

  private PlayerCommands() {
    // static helpers, do not instantiate
  }

  /**
   * {@code do_pcreate}: a new player in the starting room ({@code @pcreate}), or a robot -- a
   * player owned by its creator's owner, costing {@code robot_cost} -- arriving in the creator's
   * location ({@code @robot}).
   */
  @MushCommand(
      name = "@pcreate",
      perms = CommandAccess.WIZARD | CommandAccess.GBL_BUILD,
      key = PCRE_PLAYER,
      callSequence = CallSequence.TWO_ARG)
  @MushCommand(
      name = "@robot",
      perms =
          CommandAccess.NO_SLAVE
              | CommandAccess.GBL_BUILD
              | CommandAccess.NO_GUEST
              | CommandAccess.PLAYER,
      key = PCRE_ROBOT,
      callSequence = CallSequence.TWO_ARG)
  private static void pcreate(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String pass) {
    boolean robot = key == PCRE_ROBOT;
    MushObject owner = robot ? db.get(player.getOwner()) : null;
    MushObject made =
        Players.create(
            db,
            name,
            pass,
            false,
            owner,
            () -> {
              int cost = 0;
              int quota = db.config().startingQuota();
              if (robot) {
                if (!MushObject.isGood(owner)) {
                  return false;
                }
                if (!AttributeAccess.inherits(db, player)) {
                  Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
                  return false;
                }
                cost = db.config().robotCost();
                quota = db.config().playerQuota();
              }
              if (!ChownCommands.canPayFees(ctx, player, player, cost, quota, ObjectType.PLAYER)) {
                return false;
              }
              Money.payFees(db, player, cost, quota, ObjectType.PLAYER);
              return true;
            },
            message -> Notify.notify(ctx, player, message));
    if (made == null) {
      Notify.notifyQuiet(ctx, player, "Failure creating '" + name + "'");
      return;
    }
    // create_player's comsys join, robots included
    Modules.of(db).playerCreated(ctx, made, false);
    BuildCommands.updateNewObjects(player, made);
    GameLog.at(ctx.database().config(), LogCategory.CREATE)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("created", GameLog.object(made))
        .log(robot ? "robot created" : "player created");
    if (robot) {
      Movement.moveObject(ctx, made, player.getLocation());
      Notify.notifyQuiet(
          ctx,
          player,
          "New robot '"
              + name
              + "' ("
              + made.getDbRef()
              + ") created with password '"
              + pass
              + "'");
      Notify.notifyQuiet(ctx, player, "Your robot has arrived.");
    } else {
      Movement.moveObject(ctx, made, Players.startRoom(db));
      Notify.notifyQuiet(
          ctx,
          player,
          "New player '"
              + name
              + "' ("
              + made.getDbRef()
              + ") created with password '"
              + pass
              + "'");
    }
  }

  /** {@code do_password}: {@code @password <old>=<new>}, for a player with a password. */
  @MushCommand(
      name = "@password",
      perms = CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG)
  private static void password(
      ExecutionContext ctx, MushObject player, String oldPass, String newPass) {
    AttributeValue stored = player.getAttribute(BuiltinAttributes.PASS);
    if (stored == null || stored.text().isEmpty() || !Players.checkPassword(player, oldPass)) {
      Notify.notify(ctx, player, "Sorry.");
      return;
    }
    String problem = ObjectNames.passwordProblem(newPass, ctx.database().config().saferPasswords());
    if (problem != null) {
      Notify.notify(ctx, player, problem);
      return;
    }
    Players.setPassword(player, newPass);
    GameLog.at(ctx.database().config(), LogCategory.SECURITY)
        .addKeyValue("player", GameLog.object(player))
        .log("password changed");
    Notify.notify(ctx, player, "Password changed.");
  }

  /**
   * {@code do_power}/{@code power_set}: {@code @power <object>=[!]<power>} on something one
   * controls; wizards set most powers, God the rest.
   */
  @MushCommand(name = "@power", callSequence = CallSequence.TWO_ARG)
  private static void power(
      ExecutionContext ctx, MushObject player, Database db, String name, String flag) {
    if (flag == null || flag.isEmpty()) {
      Notify.notifyQuiet(ctx, player, "I don't know what you want to set!");
      return;
    }
    MushObject thing = Matching.matchControlled(ctx, name);
    if (thing == null) {
      return;
    }
    int i = CLocale.skipSpace(flag, 0);
    boolean negate = i < flag.length() && flag.charAt(i) == '!';
    if (negate) {
      i = CLocale.skipSpace(flag, i + 1);
    }
    String powerName = flag.substring(i);
    if (powerName.isEmpty()) {
      Notify.notify(
          ctx,
          player,
          negate ? "You must specify a power to clear." : "You must specify a power to set.");
      return;
    }
    // find_power: lowercased, then the exact table name
    Optional<Power> found = Power.forName(powerName);
    if (found.isEmpty()) {
      Notify.notify(ctx, player, "I don't understand that power.");
      return;
    }
    Power power = found.get();
    if (!mayGive(db, player, thing, power)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (negate) {
      thing.removePower(power);
    } else {
      thing.addPower(power);
    }
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, negate ? "Cleared." : "Set.");
    }
  }

  /** The {@code ph_*} handlers: whether {@code player} may give or take {@code power}. */
  private static boolean mayGive(Database db, MushObject player, MushObject target, Power power) {
    if (AttributeAccess.isGod(player)) {
      return true;
    }
    boolean onPlayer = target.getType() == ObjectType.PLAYER;
    return switch (db.setterOf(power)) {
      case ANY -> true;
      case WIZARD -> AttributeAccess.isWizard(db, player);
      case WIZ_ROYALTY -> AttributeAccess.isWizRoy(db, player);
      case RESTRICT_PLAYER -> !onPlayer || AttributeAccess.isWizard(db, player);
      case PRIVILEGED ->
          player.getType() == ObjectType.PLAYER
              && player.getOwner().equals(player.getDbRef())
              && !onPlayer
              && player.hasPower(power);
      default -> false; // God's
    };
  }

  // --- @alias ---

  /**
   * {@code do_alias}: a player's {@code Alias} is another name it's found by (checked as a player
   * name, and not in use; empty removes it); any other object's is an ordinary attribute.
   */
  @MushCommand(
      name = "@alias",
      perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      callSequence = CallSequence.TWO_ARG)
  static void alias(
      ExecutionContext ctx, MushObject player, Database db, String name, String alias) {
    MushObject thing = Matching.matchControlled(ctx, name);
    if (thing == null) {
      return;
    }
    AttributeAccess.Resolved old = AttributeAccess.getInherited(db, thing, BuiltinAttributes.ALIAS);
    boolean quiet = player.hasFlag(Flag.QUIET);
    if (thing.getType() != ObjectType.PLAYER) {
      if (!AttributeAccess.setAttr(ctx, player, thing, BuiltinAttributes.ALIAS, old.flags())) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
      setAlias(player, thing, alias, old.flags());
      if (!quiet) {
        Notify.notifyQuiet(ctx, player, "Set.");
      }
      return;
    }
    String trimmed = CLocale.compressSpaces(alias); // trim_spaces
    if (!AttributeAccess.controls(ctx, player, thing)) {
      // ALIAS is God's to write, so Set_attr can't decide this
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
    } else if (trimmed.isEmpty()) {
      db.removePlayerAlias(thing, old.text());
      thing.clearAttribute(BuiltinAttributes.ALIAS);
      if (!quiet) {
        Notify.notifyQuiet(ctx, player, "Alias removed.");
      }
    } else if (ObjectMatching.lookupPlayer(db, null, trimmed, false) != null) {
      Notify.notifyQuiet(ctx, player, "That name is already in use.");
    } else if (!Players.badNameCheck(db, trimmed)
        || !ObjectNames.okPlayerName(db.text(), trimmed, db.config().playerNameSpaces())) {
      Notify.notifyQuiet(ctx, player, "That's a silly name for a player!");
    } else {
      db.removePlayerAlias(thing, old.text());
      setAlias(player, thing, trimmed, old.flags());
      if (db.addPlayerAlias(thing, trimmed)) {
        if (!quiet) {
          Notify.notifyQuiet(ctx, player, "Alias set.");
        }
      } else {
        Notify.notifyQuiet(
            ctx, player, "That name is already in use or is illegal, alias cleared.");
        thing.clearAttribute(BuiltinAttributes.ALIAS);
      }
    }
  }

  /** {@code atr_add(thing, A_ALIAS, text, Owner(player), flags)}. */
  private static void setAlias(
      MushObject player, MushObject thing, String text, Set<AttributeFlag> flags) {
    thing.setAttribute(
        BuiltinAttributes.ALIAS,
        AttributeValue.builder()
            .text(text)
            .flags(flags)
            .setterOwner(player.getOwner())
            .objectOwner(thing.getOwner())
            .build());
  }

  // --- @last ---

  /**
   * {@code do_last}: the login record of a player one controls (oneself without a name): how many
   * logins succeeded and failed, and where the last ones came from.
   */
  @MushCommand(
      name = "@last",
      perms = CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  static void last(ExecutionContext ctx, MushObject player, Database db, String who) {
    MushObject target;
    if (who.isEmpty() || NameMatching.stringCompare(db.text(), who, "me")) {
      target = db.get(player.getOwner());
    } else {
      target = ObjectMatching.lookupPlayer(db, player, who);
    }
    if (target == null) {
      Notify.notify(ctx, player, "I couldn't find that player.");
      return;
    }
    if (!AttributeAccess.controls(ctx, player, target)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    AttributeValue data = target.getAttribute(BuiltinAttributes.LOGINDATA);
    LoginData record = LoginData.decode(data == null ? "" : data.text());
    Notify.notify(ctx, player, "Total successful connects: " + record.totalGood());
    for (int i = 0; i < LoginData.GOOD; i++) {
      showLogin(ctx, player, record.good(i));
    }
    Notify.notify(ctx, player, "Total failed connects: " + record.totalBad());
    for (int i = 0; i < LoginData.BAD; i++) {
      showLogin(ctx, player, record.bad(i));
    }
  }

  /**
   * {@code disp_from_on}, called with its two arguments the other way round, as C does: "From" is
   * followed by the host and "On" by the time.
   */
  private static void showLogin(ExecutionContext ctx, MushObject player, LoginData.Entry entry) {
    if (entry.isSet()) {
      Notify.notify(ctx, player, "     From: " + entry.host() + "   On: " + entry.time());
    }
  }
}
