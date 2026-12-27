package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Database upkeep: {@code game.c}'s {@code @dump} and {@code @shutdown}, and {@code vattr.c}'s
 * {@code @dbclean}, over the database's {@code Dumps} -- the server saves it at checkpoints ({@link
 * #checkpoint}), on {@code @dump} and when it stops.
 */
public final class DumpCommands {

  static final int DUMP_STRUCT = 1;
  static final int DUMP_TEXT = 2;
  static final int DUMP_FLATFILE = 8;
  static final int SHUTDN_COREDUMP = 2;

  private DumpCommands() {
    // command provider, do not instantiate
  }

  /**
   * {@code do_dump}: dumps now. The switches are C's GDBM and flatfile choices; jmush has one kind
   * of dump, which {@code /structure}, {@code /text} and {@code /flatfile} all make (C flatfiles
   * come from the {@code jmush-flatfile} tool).
   */
  @MushCommand(
      name = "@dump",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.NO_ARGS,
      switches = {
        @CommandSwitch(name = "structure", minLength = 1, key = DUMP_STRUCT, multiple = true),
        @CommandSwitch(name = "text", minLength = 1, key = DUMP_TEXT, multiple = true),
        @CommandSwitch(name = "flatfile", minLength = 1, key = DUMP_FLATFILE, multiple = true)
      })
  private static void dump(ExecutionContext ctx, MushObject player) {
    if (stillDumping(ctx, player)) {
      return;
    }
    Notify.notify(ctx, player, "Dumping...");
    checkpoint(ctx);
  }

  /** {@code mudstate.dumping}: tells {@code player} if a dump is still being written. */
  private static boolean stillDumping(ExecutionContext ctx, MushObject player) {
    if (!ctx.database().dumps().running()) {
      return false;
    }
    Notify.notify(ctx, player, "Dumping. Please try again later.");
    return true;
  }

  /**
   * {@code fork_and_dump}: {@code dump_message} to everyone connected, the modules' {@code
   * DumpListener}s (C's {@code check_mail_expiration}), the dump, then {@code postdump_message} --
   * which, as in C with {@code fork_dump}, comes when the dump has begun: it's written while the
   * game goes on.
   */
  public static void checkpoint(ExecutionContext ctx) {
    Database db = ctx.database();
    String before = db.config().dumpMessage();
    if (!before.isEmpty()) {
      Notify.rawBroadcast(ctx, null, before);
    }
    Modules.of(db).beforeDump(ctx);
    db.dumps().start();
    String after = db.config().postdumpMessage();
    if (!after.isEmpty()) {
      Notify.rawBroadcast(ctx, null, after);
    }
  }

  /**
   * {@code do_shutdown}: tells everyone connected who shut the game down and stops the server,
   * which then closes the connections ("Going down - Bye") and dumps. The message only goes to C's
   * log. {@code /abort} ends the server at once without saving ({@link AbortedException}).
   */
  @MushCommand(
      name = "@shutdown",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.ONE_ARG,
      switches =
          @CommandSwitch(
              name = "abort",
              minLength = 1,
              perms = CommandAccess.WIZARD,
              key = SHUTDN_COREDUMP))
  private static void shutdown(ExecutionContext ctx, MushObject player, Database db, int key) {
    MushObject owner = db.get(player.getOwner());
    if ((key & SHUTDN_COREDUMP) != 0) {
      Notify.rawBroadcast(
          ctx, null, "GAME: Aborted by " + (owner == null ? player : owner).getName());
      throw new AbortedException("@shutdown/abort by " + GameLog.object(player));
    }
    GameLog.at(db.config(), LogCategory.SERVER)
        .addKeyValue("player", GameLog.object(player))
        .log("shutdown");
    Notify.rawBroadcast(
        ctx, null, "GAME: Shutdown by " + (owner == null ? player : owner).getName());
    db.connections().shutdown();
  }

  /**
   * {@code do_logrotate}: C closes and renames its log files; jmush's rolling is Logback's business
   * (its configuration's rolling policy), so this only answers and records the request.
   */
  @MushCommand(name = "@logrotate", perms = CommandAccess.GOD, callSequence = CallSequence.NO_ARGS)
  private static void logrotate(ExecutionContext ctx, MushObject player, Database db) {
    Notify.notify(ctx, player, "Logs rotated.");
    GameLog.at(db.config(), LogCategory.SERVER)
        .addKeyValue("player", GameLog.object(player))
        .log("@logrotate: rolling is the logging configuration's");
  }

  /**
   * {@code do_hashresize}: C makes its hash tables larger; jmush's grow by themselves, so this only
   * answers.
   */
  @MushCommand(name = "@hashresize", perms = CommandAccess.GOD, callSequence = CallSequence.NO_ARGS)
  private static void hashresize(ExecutionContext ctx, MushObject player) {
    Notify.notify(ctx, player, "Resized.");
  }

  /**
   * {@code boot_slave}: C starts its host name lookup process again, silently; jmush has none (it
   * doesn't look names up).
   */
  @MushCommand(
      name = "@startslave",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.NO_ARGS)
  private static void startslave() {}

  /**
   * {@code do_restart}: a new server takes over this one's connections, which the relay holds
   * meanwhile. Everything but players' connections is as after any other start (the queue is gone,
   * {@code @startup}s run), as in C. Unlike C, it refuses without a relay -- everyone would be
   * disconnected -- and if the dump fails.
   */
  @MushCommand(name = "@restart", perms = CommandAccess.WIZARD, callSequence = CallSequence.NO_ARGS)
  private static void restart(ExecutionContext ctx, MushObject player, Database db) {
    if (!db.connections().canRestart()) {
      Notify.notify(ctx, player, "The server isn't running behind a relay: it can only @shutdown.");
      return;
    }
    if (stillDumping(ctx, player)) {
      return;
    }
    announceRestart(ctx, player);
    if (!db.dumps().dump()) {
      Notify.rawBroadcast(ctx, null, "GAME: The database couldn't be saved. No restart.");
      return;
    }
    db.connections().restart();
  }

  /**
   * C's {@code SIGUSR1}, {@code do_restart(GOD, GOD, 0)}: the server has been told to go, so it
   * does, and dumps on the way out.
   */
  public static void restartOnSignal(ExecutionContext ctx) {
    announceRestart(ctx, ctx.database().get(Database.GOD));
    ctx.database().connections().restart();
  }

  private static void announceRestart(ExecutionContext ctx, MushObject player) {
    GameLog.at(ctx.database().config(), LogCategory.SERVER)
        .addKeyValue("player", GameLog.object(player))
        .log("restart");
    MushObject owner = ctx.database().get(player.getOwner());
    Notify.rawBroadcast(
        ctx,
        null,
        "GAME: Restart by " + (owner == null ? player : owner).getName() + ", please wait.");
    Destruction.dbck(ctx, null);
  }

  /**
   * {@code do_dbclean}: forgets every user-defined attribute name no object has a value of. Freed
   * numbers aren't reused (new names always take the next), and the names that stay keep theirs.
   * Only God may, as in C; a {@code @cron} entry on God can run it regularly.
   */
  @MushCommand(name = "@dbclean", perms = CommandAccess.GOD, callSequence = CallSequence.NO_ARGS)
  private static void dbclean(ExecutionContext ctx, Database db) {
    Notify.rawBroadcast(ctx, null, "GAME: Cleaning database. Game may freeze for a few minutes.");
    Set<AttributeDefinition> used = Collections.newSetFromMap(new IdentityHashMap<>());
    for (int i = 0; i < db.top(); i++) {
      MushObject obj = db.get(i);
      if (obj != null) {
        used.addAll(obj.getAttributes().keySet());
      }
    }
    for (AttributeDefinition definition : db.attributes().userDefinitions()) {
      if (!used.contains(definition)) {
        db.attributes().delete(definition.name());
      }
    }
    Notify.rawBroadcast(ctx, null, "GAME: Database cleaning complete.");
  }
}
