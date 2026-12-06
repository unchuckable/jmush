package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.CronTable;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code timer.c}'s cron commands -- {@code @cron}, {@code @crondel}, {@code @crontab} -- over
 * {@link CronTable}, and {@code check_cron}, which {@code GameServer} runs at every minute.
 */
public final class CronCommands {

  private CronCommands() {
    // command provider, do not instantiate
  }

  /** {@code do_cron}: {@code @cron <obj>/<attr>=<time string>}. */
  @MushCommand(
      name = "@cron",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  private static void cron(
      ExecutionContext ctx, MushObject player, Database db, String what, String timestr) {
    if (timestr == null || timestr.isEmpty()) {
      Notify.notify(ctx, player, "No times given.");
      return;
    }
    Matching.Target target = Matching.parseAttrib(ctx, what);
    if (target == null || target.attribute() == null || !MushObject.isGood(target.thing())) {
      Notify.notify(ctx, player, "No match.");
      return;
    }
    if (!AttributeAccess.controls(ctx, player, target.thing())) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    CronTable.Result result =
        db.cron()
            .add(
                target.thing().getDbRef(),
                target.attribute(),
                timestr,
                message -> Notify.notify(ctx, player, message));
    Notify.notify(
        ctx,
        player,
        switch (result) {
          case SYNTAX_ERROR -> "Syntax errors. No cron entry made.";
          case EXISTS -> "That cron entry already exists.";
          case ADDED -> "Cron entry added.";
        });
  }

  /**
   * {@code do_crondel}: {@code @crondel <obj>/<attr>} removes that attribute's entries, {@code
   * @crondel #<n>} all of the object's. C's quirks kept: an unknown attribute on a matched object
   * says "No match." and then removes all of the object's entries anyway; a bare {@code #} is
   * {@code #0}.
   */
  @MushCommand(
      name = "@crondel",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  private static void crondel(ExecutionContext ctx, MushObject player, Database db, String what) {
    if (what == null || what.isEmpty()) {
      Notify.notify(ctx, player, "No match.");
      return;
    }
    Matching.Target target = Matching.parseAttrib(ctx, what);
    MushObject thing = target == null ? null : target.thing();
    AttributeDefinition attribute = target == null ? null : target.attribute();
    if (attribute == null) {
      DbRef ref = what.charAt(0) == '#' ? parseDbref(what) : DbRef.NOTHING;
      if (ref.equals(DbRef.NOTHING)) {
        Notify.notify(ctx, player, "No match.");
      }
      if (what.charAt(0) == '#') {
        thing = db.get(ref);
      }
    }
    if (!MushObject.isGood(thing) || !AttributeAccess.controls(ctx, player, thing)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    int count = db.cron().clear(thing.getDbRef(), attribute);
    Notify.notify(ctx, player, "Removed " + count + " cron entries.");
  }

  /** {@code db.c}'s {@code parse_dbref} after the {@code #}: only digits, else NOTHING. */
  private static DbRef parseDbref(String what) {
    for (int i = 1; i < what.length(); i++) {
      if (!CLocale.isDigit(what.charAt(i))) {
        return DbRef.NOTHING;
      }
    }
    int x = CNumbers.atoi(what, 1, what.length());
    return x >= 0 ? DbRef.of(x) : DbRef.NOTHING;
  }

  /**
   * {@code do_crontab}: the entries of {@code <obj>}, or without one those of one's own objects
   * (everyone's with See_Queue).
   */
  @MushCommand(
      name = "@crontab",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void crontab(ExecutionContext ctx, MushObject player, Database db, String what) {
    MushObject thing = null;
    if (what != null && !what.isEmpty()) {
      thing = Matching.matchThing(ctx, what);
      if (!MushObject.isGood(thing)) {
        return;
      }
      if (!AttributeAccess.controls(ctx, player, thing)) {
        Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
    }
    boolean seeQueue = player.hasPower(Power.SEE_QUEUE) || AttributeAccess.isWizRoy(db, player);
    int count = 0;
    for (CronTable.Entry e : List.copyOf(db.cron().entries())) {
      MushObject obj = db.get(e.object());
      boolean listed =
          thing == null
              ? (obj != null && obj.getOwner().equals(player.getDbRef())) || seeQueue
              : e.object().equals(thing.getDbRef());
      if (!listed) {
        continue;
      }
      count++;
      String name = Looking.unparseObject(ctx, player, e.object(), false);
      AttributeDefinition ap = e.attribute();
      if (db.attributes().byId(ap.id()).orElse(null) != ap) {
        Notify.notify(
            ctx,
            player,
            name + " has a cron entry that contains bad attribute number " + ap.id() + ".");
      } else {
        Notify.notify(ctx, player, name + "/" + ap.name() + ": " + e.text());
      }
    }
    Notify.notify(
        ctx, player, "Matched " + count + " cron " + (count == 1 ? "entry" : "entries") + ".");
  }

  /**
   * {@code process_preload}'s {@code @daily} part: an entry for {@code thing} if it or a parent
   * ({@code ITER_PARENTS}) has a {@code Daily} attribute -- so an inherited one runs too, which
   * setting it at runtime doesn't arrange.
   */
  public static void preloadDaily(Database db, MushObject thing) {
    MushObject p = thing;
    for (int level = 0;
        MushObject.isGood(p) && level < db.config().parentRecursionLimit();
        level++, p = db.get(p.getParent())) {
      if (p.hasFlag(Flag.HAS_DAILY)) {
        db.cron().add(thing.getDbRef(), BuiltinAttributes.DAILY, db.dailyTime(), message -> {});
        return;
      }
    }
  }

  /**
   * {@code check_cron}: queues every entry due at {@code epochSecond} (local time, by the
   * database's clock) for its object, with no arguments, if the attribute (inherited) has text.
   */
  public static void check(CommandProcessor processor, long epochSecond) {
    Database db = processor.database();
    LocalDateTime time =
        LocalDateTime.ofInstant(Instant.ofEpochSecond(epochSecond), db.clock().getZone());
    for (CronTable.Entry e : db.cron().due(time)) {
      MushObject obj = db.get(e.object());
      if (!MushObject.isGood(obj)) {
        continue;
      }
      String command = AttributeAccess.getInherited(db, obj, e.attribute()).text();
      if (!command.isEmpty()) {
        Queue.waitQue(
            processor.context(obj),
            obj,
            obj,
            0,
            null,
            null,
            command,
            List.of(),
            CommandQueue.emptyRegisters());
      }
    }
  }
}
