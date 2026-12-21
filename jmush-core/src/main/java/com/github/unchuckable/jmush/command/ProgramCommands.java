package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;

/**
 * {@code predicates.c}'s interactive input: {@code @program} has a connected player's next line go
 * to an attribute's commands instead of being a command, {@code @quitprogram} ends that. The
 * waiting itself is the server's ({@link Connections#startProgram}), since C keeps it on the
 * player's connections.
 */
final class ProgramCommands {

  private ProgramCommands() {
    // command provider, do not instantiate
  }

  /**
   * {@code do_prog}: {@code @program <player>=<obj>/<attr>[:<message>]}. As in C, the player hears
   * the message before the attribute is looked at, and the attribute's text (kept in the player's
   * {@code ProgCmd}) replaces a pending program's even though "Input already pending." refuses the
   * new one.
   */
  @MushCommand(
      name = "@program",
      perms = CommandAccess.PUBLIC,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  static void program(
      ExecutionContext ctx, MushObject player, Database db, String name, String command) {
    if (Notify.refusedInRequest(ctx, player)) {
      return;
    }
    if (name == null || name.isEmpty()) {
      Notify.notify(ctx, player, "No players specified.");
      return;
    }
    MushObject doer = Matching.matchThing(ctx, name);
    if (!programmable(ctx, player, doer)) {
      return;
    }
    ParseTo cursor = new ParseTo(command == null ? "" : command, db.config().spaceCompress());
    String spec = cursor.next(':', ParseTo.STRIP);
    String message = cursor.rest();
    if (message != null && !message.isEmpty()) {
      Notify.notify(ctx, doer, message);
    }
    Matching.Target target = Matching.parseAttrib(ctx, spec);
    if (target == null || target.attribute() == null) {
      Notify.notify(ctx, player, "No such attribute.");
      return;
    }
    AttributeAccess.Resolved value =
        target.resolved().text().isEmpty()
            ? null
            : nearestValue(db, target.thing(), target.attribute());
    if (value == null) {
      Notify.notify(ctx, player, "Attribute not present on object.");
      return;
    }
    if (!AttributeAccess.isGod(player)
        && (AttributeAccess.isGod(target.thing())
            || !AttributeAccess.seeAttr(
                ctx, player, target.thing(), target.attribute(), value.owner(), value.flags())
            || !(AttributeAccess.isWizard(db, player)
                || value.owner().equals(player.getOwner())))) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    doer.setAttribute(BuiltinAttributes.PROGCMD, value.text());
    Connections connections = db.connections();
    if (connections.program(doer) != null) {
      Notify.notify(ctx, player, "Input already pending.");
      return;
    }
    connections.startProgram(
        doer, new Connections.Program(player.getDbRef(), ctx.command().registerTexts()));
  }

  /** {@code do_quitprog}: {@code @quitprogram [<player>]}. */
  @MushCommand(
      name = "@quitprogram",
      perms = CommandAccess.PUBLIC,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  static void quitProgram(ExecutionContext ctx, MushObject player, Database db, String name) {
    MushObject doer = name.isEmpty() ? player : Matching.matchThing(ctx, name);
    if (!programmable(ctx, player, doer)) {
      return;
    }
    if (db.connections().program(doer) == null) {
      Notify.notify(ctx, player, "Player is not in an @program.");
      return;
    }
    db.connections().endProgram(doer);
    Notify.notify(ctx, player, "@program cleared.");
    Notify.notify(ctx, doer, "Your @program has been terminated.");
  }

  /** {@code ok_program}; {@code doer} is {@code null} if nothing matched. */
  private static boolean programmable(ExecutionContext ctx, MushObject player, MushObject doer) {
    Database db = ctx.database();
    MushObject owner = db.get(player.getOwner());
    boolean prog = hasProg(db, player) || (owner != null && hasProg(db, owner));
    if ((!prog && !AttributeAccess.controls(ctx, player, doer))
        || (doer != null && AttributeAccess.isGod(doer) && !AttributeAccess.isGod(player))) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return false;
    }
    if (!MushObject.isGood(doer) || doer.getType() != ObjectType.PLAYER) {
      Notify.notify(ctx, player, "No such player.");
      return false;
    }
    if (!doer.hasFlag(Flag.CONNECTED)) {
      Notify.notify(ctx, player, "Sorry, that player is not connected.");
      return false;
    }
    return true;
  }

  /** {@code Prog(c)}. */
  private static boolean hasProg(Database db, MushObject c) {
    return c.hasPower(Power.PROG) || AttributeAccess.isWizard(db, c);
  }

  /**
   * {@code do_prog}'s walk up the parents with {@code atr_get_info}: the first value, PRIVATE or
   * not, with its own object's owner unless it has another.
   */
  private static AttributeAccess.Resolved nearestValue(
      Database db, MushObject thing, AttributeDefinition attribute) {
    MushObject current = thing;
    for (int level = 0;
        MushObject.isGood(current) && level < db.config().parentRecursionLimit();
        level++) {
      AttributeAccess.Resolved value = AttributeAccess.get(current, attribute);
      if (!value.text().isEmpty()) {
        return value;
      }
      current = db.get(current.getParent());
    }
    return null;
  }
}
