package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Players and their powers: {@code @pcreate} and {@code @robot} ({@code create.c}), {@code
 * @password} ({@code player.c}) and {@code @power} ({@code set.c}/{@code powers.c}).
 */
final class PlayerCommands {

  private static final int PCRE_PLAYER = 1;
  private static final int PCRE_ROBOT = 2;

  /** The powers {@code gen_powers} gives {@code ph_god}; the rest are {@code ph_wiz}. */
  private static final Set<Power> GOD_POWERS =
      EnumSet.of(Power.CONTROL_ALL, Power.GUEST, Power.USE_SQL);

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
              if (!MushObject.isGood(owner)) {
                return false;
              }
              if (!AttributeAccess.inherits(db, player)) {
                Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
                return false;
              }
              int cost = db.config().robotCost();
              if (!ChownCommands.canPayFees(ctx, player, player, cost)) {
                return false;
              }
              Money.payFor(db, player, cost);
              return true;
            },
            message -> Notify.notify(ctx, player, message));
    if (made == null) {
      Notify.notifyQuiet(ctx, player, "Failure creating '" + name + "'");
      return;
    }
    BuildCommands.updateNewObjects(player, made.getDbRef(), 3);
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
    String problem = ObjectNames.passwordProblem(newPass);
    if (problem != null) {
      Notify.notify(ctx, player, problem);
      return;
    }
    Players.setPassword(player, newPass);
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
    boolean allowed =
        GOD_POWERS.contains(power)
            ? AttributeAccess.isGod(player)
            : AttributeAccess.isWizard(db, player) || AttributeAccess.isGod(player);
    if (!allowed) {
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
}
