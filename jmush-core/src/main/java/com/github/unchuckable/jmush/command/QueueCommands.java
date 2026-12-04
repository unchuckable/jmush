package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The queue commands: {@code @trigger}, {@code @wait}, {@code @notify}, {@code @drain}, {@code
 * @halt} and {@code @ps}.
 */
final class QueueCommands {

  private static final int HALT_ALL = 1;
  private static final int PS_BRIEF = 0;
  private static final int PS_LONG = 1;
  private static final int PS_SUMM = 2;
  private static final int PS_ALL = 4;
  private static final int TRIG_QUIET = 1;

  private QueueCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    return List.of(
        new CommandEntry(
            "@halt",
            List.of(Switch.of("all", 1, HALT_ALL)),
            CommandAccess.NO_SLAVE,
            0,
            CallSequence.ONE_ARG | CallSequence.INTERP,
            QueueCommands::halt),
        new CommandEntry(
            "@drain",
            List.of(),
            CommandAccess.GBL_INTERP | CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
            CommandQueue.DRAIN,
            CallSequence.TWO_ARG,
            QueueCommands::notifyCommand),
        new CommandEntry(
            "@notify",
            List.of(
                Switch.of("all", 1, CommandQueue.NOTIFY_ALL),
                Switch.of("first", 1, CommandQueue.NOTIFY_FIRST)),
            CommandAccess.GBL_INTERP | CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
            CommandQueue.NOTIFY_FIRST,
            CallSequence.TWO_ARG,
            QueueCommands::notifyCommand),
        new CommandEntry(
            "@ps",
            List.of(
                Switch.of("all", 1, PS_ALL | Switch.MULTIPLE),
                Switch.of("brief", 1, PS_BRIEF),
                Switch.of("long", 1, PS_LONG),
                Switch.of("summary", 1, PS_SUMM)),
            CommandAccess.PUBLIC,
            0,
            CallSequence.ONE_ARG | CallSequence.INTERP,
            QueueCommands::ps),
        new CommandEntry(
            "@trigger",
            List.of(Switch.of("quiet", 1, TRIG_QUIET)),
            CommandAccess.GBL_INTERP,
            0,
            CallSequence.TWO_ARG | CallSequence.ARGV,
            QueueCommands::trigger),
        new CommandEntry(
            "@wait",
            List.of(),
            CommandAccess.GBL_INTERP,
            0,
            CallSequence.TWO_ARG
                | CallSequence.CMDARG
                | CallSequence.NOINTERP
                | CallSequence.STRIP_AROUND,
            QueueCommands::waitCommand));
  }

  // --- @trigger ---

  /** {@code do_trigger}: queues {@code obj/attr} for {@code obj}, with the given arguments. */
  private static void trigger(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    Matching.Target target = Matching.parseAttrib(ctx, call.arg1());
    if (target == null || target.attribute() == null) {
      Notify.notifyQuiet(ctx, player, "No match.");
      return;
    }
    if (!AttributeAccess.controls(ctx, player, target.thing())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    Verbs.perform(
        ctx, player, target.thing(), null, null, null, null, target.attribute(), call.args());
    if ((call.key() & TRIG_QUIET) == 0 && !player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Triggered.");
    }
  }

  // --- @wait ---

  /**
   * {@code do_wait}: {@code @wait <seconds>=<commands>} queues them for later; {@code @wait
   * <obj>[/<seconds>|/<attr>]=<commands>} on a semaphore (its count goes up; if it was negative --
   * over-notified -- they run right away).
   */
  private static void waitCommand(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    String event = call.arg1();
    String command = call.arg2();
    List<String> cargs = new ArrayList<>();
    for (int i = 0; i < ctx.argumentCount(); i++) {
      cargs.add(ctx.getArgument(i).asString());
    }
    String[] registers = ctx.command().registerTexts();
    if (CNumbers.isNumber(event)) {
      Queue.waitQue(
          ctx, player, call.cause(), CNumbers.atoi(event), null, null, command, cargs, registers);
      return;
    }
    ParseTo cursor = new ParseTo(event, db.config().spaceCompress());
    String what = cursor.next('/', 0);
    String rest = cursor.done() ? null : cursor.rest();
    MushObject thing = matchSemaphore(ctx, player, what);
    if (thing == null) {
      return;
    }
    AttributeDefinition attribute = BuiltinAttributes.SEMAPHORE;
    int howLong = 0;
    if (rest != null && !rest.isEmpty()) {
      if (CNumbers.isNumber(rest)) {
        howLong = CNumbers.atoi(rest);
      } else {
        AttributeDefinition named = db.attributes().lookup(rest);
        if (named == null) {
          Optional<AttributeDefinition> made = db.attributes().getOrCreate(rest);
          if (made.isEmpty()) {
            Notify.notifyQuiet(ctx, player, "Invalid attribute.");
            return;
          }
          named = made.get();
        }
        var info = AttributeAccess.getInherited(db, thing, named);
        if (!AttributeAccess.setAttr(ctx, player, thing, named, info.flags())) {
          Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
          return;
        }
        attribute = named;
      }
    }
    MushObject semaphore = thing;
    if (CommandQueue.addTo(db, player, thing, 1, attribute) <= 0) {
      // over-notified: run it right away
      semaphore = null;
      howLong = 0;
    }
    Queue.waitQue(
        ctx, player, call.cause(), howLong, semaphore, attribute, command, cargs, registers);
  }

  /**
   * The semaphore {@code @wait} and {@code @notify} name: matched like everything (both C's
   * messages on failure, the matcher's and "No match."), and controlled or LINK_OK; else {@code
   * null}, the player told.
   */
  private static MushObject matchSemaphore(ExecutionContext ctx, MushObject player, String what) {
    ObjectMatching md = ObjectMatching.init(ctx, player, what == null ? "" : what, null);
    md.matchEverything(Set.of());
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
      Notify.notify(ctx, player, "No match.");
      return null;
    }
    if (!AttributeAccess.controls(ctx, player, thing)
        && !(thing.hasFlag(Flag.LINK_OK) && thing.getType().hasContents())) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return null;
    }
    return thing;
  }

  // --- @notify, @drain ---

  /**
   * {@code do_notify}: {@code @notify[/all] <obj>[/<attr>][=<count>]} releases waiting commands
   * (and counts the semaphore down by {@code count} or clears it), {@code @drain} discards them.
   */
  private static void notifyCommand(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    ParseTo cursor = new ParseTo(call.arg1(), db.config().spaceCompress());
    String what = cursor.next('/', 0);
    String rest = cursor.done() ? null : cursor.rest();
    MushObject thing = matchSemaphore(ctx, player, what);
    if (thing == null) {
      return;
    }
    AttributeDefinition attribute =
        rest == null || rest.isEmpty() ? null : db.attributes().lookup(rest);
    if (attribute == null) {
      attribute = BuiltinAttributes.SEMAPHORE;
    } else {
      var info = AttributeAccess.getInherited(db, thing, attribute);
      if (!AttributeAccess.setAttr(ctx, player, thing, attribute, info.flags())) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
    }
    int count = call.arg2().isEmpty() ? 1 : CNumbers.atoi(call.arg2());
    if (count <= 0) {
      return;
    }
    db.queue().notify(db, player, thing, attribute, call.key(), count);
    if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, call.key() == CommandQueue.DRAIN ? "Drained." : "Notified.");
    }
  }

  // --- @halt ---

  /** {@code do_halt}: drops queued entries -- one's own, an object's, a player's, or all. */
  private static void halt(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    boolean all = (call.key() & HALT_ALL) != 0;
    boolean canHalt = player.hasPower(Power.HALT) || AttributeAccess.isWizard(db, player);
    if (all && !canHalt) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    DbRef ownerTarget;
    DbRef objectTarget = DbRef.NOTHING;
    String target = call.arg1();
    if (target.isEmpty()) {
      if (all) {
        ownerTarget = DbRef.NOTHING;
      } else {
        ownerTarget = player.getOwner();
        if (player.getType() != ObjectType.PLAYER) {
          objectTarget = player.getDbRef();
        }
      }
    } else {
      MushObject thing =
          canHalt ? Matching.matchThing(ctx, target) : Matching.matchControlled(ctx, target);
      if (thing == null) {
        return;
      }
      if (all) {
        Notify.notify(ctx, player, "Can't specify a target and /all");
        return;
      }
      if (thing.getType() == ObjectType.PLAYER) {
        ownerTarget = thing.getDbRef();
      } else {
        ownerTarget = DbRef.NOTHING;
        objectTarget = thing.getDbRef();
      }
    }
    int halted = db.queue().halt(db, ownerTarget, objectTarget);
    if (player.hasFlag(Flag.QUIET)) {
      return;
    }
    MushObject owner = db.get(player.getOwner());
    if (owner != null) {
      Notify.notify(
          ctx,
          owner,
          halted == 1 ? "1 queue entries removed." : halted + " queue entries removed.");
    }
  }

  // --- @ps ---

  /** {@code do_ps}: lists queued entries -- one's own, an object's, a player's, or all. */
  private static void ps(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    int key = call.key();
    boolean seeQueue = player.hasPower(Power.SEE_QUEUE) || AttributeAccess.isWizRoy(db, player);
    if ((key & PS_ALL) != 0 && !seeQueue) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    DbRef ownerTarget;
    DbRef objectTarget = DbRef.NOTHING;
    String target = call.arg1();
    if (target.isEmpty()) {
      if ((key & PS_ALL) != 0) {
        ownerTarget = DbRef.NOTHING;
      } else {
        ownerTarget = player.getOwner();
        if (player.getType() != ObjectType.PLAYER) {
          objectTarget = player.getDbRef();
        }
      }
    } else {
      ownerTarget = player.getOwner();
      MushObject thing = Matching.matchControlled(ctx, target);
      if (thing == null) {
        return;
      }
      if ((key & PS_ALL) != 0) {
        Notify.notify(ctx, player, "Can't specify a target and /all");
        return;
      }
      objectTarget = thing.getDbRef();
      if (thing.getType() == ObjectType.PLAYER) {
        ownerTarget = thing.getDbRef();
        objectTarget = DbRef.NOTHING;
      }
    }
    key &= ~PS_ALL;
    if (key != PS_BRIEF && key != PS_SUMM && key != PS_LONG) {
      Notify.notify(ctx, player, "Illegal combination of switches.");
      return;
    }
    CommandQueue queue = db.queue();
    long now = db.clock().instant().getEpochSecond();
    int[] p = show(ctx, key, queue.playerQueue(), ownerTarget, objectTarget, "Player", now);
    int[] o = show(ctx, key, queue.objectQueue(), ownerTarget, objectTarget, "Object", now);
    int[] w = show(ctx, key, queue.waitQueue(), ownerTarget, objectTarget, "Wait", now);
    int[] s = show(ctx, key, queue.semaphoreQueue(), ownerTarget, objectTarget, "Semaphore", now);
    String totals =
        seeQueue
            ? "Totals: Player..."
                + p[1]
                + "/"
                + p[0]
                + "["
                + p[2]
                + "del]  Object..."
                + o[1]
                + "/"
                + o[0]
                + "["
                + o[2]
                + "del]  Wait..."
                + w[1]
                + "/"
                + w[0]
                + "  Semaphore..."
                + s[1]
                + "/"
                + s[0]
            : "Totals: Player..."
                + p[1]
                + "/"
                + p[0]
                + "  Object..."
                + o[1]
                + "/"
                + o[0]
                + "  Wait..."
                + w[1]
                + "/"
                + w[0]
                + "  Semaphore..."
                + s[1]
                + "/"
                + s[0];
    Notify.notify(ctx, player, totals);
  }

  /**
   * {@code show_que}: the entries of one queue {@code player} wants listed (unless summarizing);
   * returns {total, wanted, deleted}.
   */
  private static int[] show(
      ExecutionContext ctx,
      int key,
      List<CommandQueue.Entry> entries,
      DbRef ownerTarget,
      DbRef objectTarget,
      String header,
      long now) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    int total = 0;
    int wanted = 0;
    int deleted = 0;
    for (CommandQueue.Entry entry : entries) {
      total++;
      if (!wanted(db, entry, ownerTarget, objectTarget)) {
        if (entry.player().equals(DbRef.NOTHING)) {
          deleted++;
        }
        continue;
      }
      wanted++;
      if (key == PS_SUMM) {
        continue;
      }
      if (wanted == 1) {
        Notify.notify(ctx, player, "----- " + header + " Queue -----");
      }
      String who = Looking.unparseObject(ctx, player, entry.player(), false);
      boolean semaphore = MushObject.isGood(db.get(entry.semaphore()));
      String line;
      if (entry.waitUntil() > 0 && semaphore) {
        line =
            "["
                + entry.semaphore()
                + "/"
                + (entry.waitUntil() - now)
                + "] "
                + who
                + ":"
                + entry.command();
      } else if (entry.waitUntil() > 0) {
        line = "[" + (entry.waitUntil() - now) + "] " + who + ":" + entry.command();
      } else if (semaphore) {
        line =
            entry.attribute() == BuiltinAttributes.SEMAPHORE || entry.attribute() == null
                ? "[" + entry.semaphore() + "] " + who + ":" + entry.command()
                : "["
                    + entry.semaphore()
                    + "/"
                    + entry.attribute().name()
                    + "] "
                    + who
                    + ":"
                    + entry.command();
      } else {
        line = who + ":" + entry.command();
      }
      Notify.notify(ctx, player, line);
      if (key == PS_LONG) {
        // C writes the arguments over the start of the name's buffer
        StringBuilder args = new StringBuilder();
        for (int i = 0; i < entry.args().size(); i++) {
          if (entry.args().get(i) == null) {
            continue;
          }
          args.append("; Arg").append((char) ('0' + i)).append("='");
          args.append(entry.args().get(i)).append('\'');
        }
        Notify.notify(
            ctx,
            player,
            "   Enactor: " + Looking.unparseObject(ctx, player, entry.cause(), false) + args);
      }
    }
    return new int[] {total, wanted, deleted};
  }

  /** {@code que_want}, for listing. */
  private static boolean wanted(
      Database db, CommandQueue.Entry entry, DbRef ownerTarget, DbRef objectTarget) {
    MushObject who = db.get(entry.player());
    if (!ownerTarget.equals(DbRef.NOTHING)
        && (who == null || !ownerTarget.equals(who.getOwner()))) {
      return false;
    }
    return objectTarget.equals(DbRef.NOTHING) || objectTarget.equals(entry.player());
  }
}
