package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.functions.builtin.InfoFunctions;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Properties;

/**
 * {@code version.c}'s {@code do_version} ({@code version}) and {@code game.c}'s {@code
 * do_timecheck} ({@code @timecheck}).
 */
public final class InfoCommands {

  static final int TIMECHECK_RESET = 1;
  static final int TIMECHECK_SCREEN = 2;
  static final int TIMECHECK_LOG = 4;

  /** The build's date and Java, from the Maven-filtered {@code jmush-build.properties}. */
  private static final Properties BUILD = build();

  private InfoCommands() {
    // command provider, do not instantiate
  }

  private static Properties build() {
    Properties properties = new Properties();
    try (InputStream in = InfoCommands.class.getResourceAsStream("/jmush-build.properties")) {
      if (in != null) {
        properties.load(in);
      }
    } catch (IOException e) {
      // no build information: the lines say unknown
    }
    return properties;
  }

  /** {@code MUSH_BUILD_DATE}: when this jmush was built. */
  public static String buildDate() {
    String date = BUILD.getProperty("build.date", "");
    return date.isEmpty() || date.startsWith("${") ? "unknown" : date;
  }

  /**
   * {@code version}: the version line ({@code version()}'s), the build date, and for wizards the
   * build information -- jmush's version and the Java it runs on, where C shows its compiler and
   * flags.
   */
  @MushCommand(name = "version", callSequence = CallSequence.NO_ARGS)
  private static void version(ExecutionContext ctx, MushObject player, Database db) {
    Notify.notify(ctx, player, InfoFunctions.VERSION);
    Notify.notify(ctx, player, "Build date: " + buildDate());
    if (AttributeAccess.isWizard(db, player)) {
      String version = BUILD.getProperty("project.version", "");
      Notify.notify(
          ctx,
          player,
          "Build info: jmush "
              + (version.isEmpty() || version.startsWith("${") ? "(development)" : version)
              + " on Java "
              + Runtime.version());
    }
  }

  /**
   * {@code @timecheck}: each object whose queued commands took time, as {@code #n<tab>msecs}, then
   * the total since the counters were cleared ({@code /screen}); {@code /reset} clears them. No
   * switch means both; {@code /log} writes each object's time into the {@code time_usage} log too.
   * The times are wall time, as C's (without {@code TRACK_USER_TIME}).
   */
  @MushCommand(
      name = "@timecheck",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.NO_ARGS,
      switches = {
        @CommandSwitch(
            name = "log",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = TIMECHECK_LOG,
            multiple = true),
        @CommandSwitch(
            name = "reset",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = TIMECHECK_RESET,
            multiple = true),
        @CommandSwitch(
            name = "screen",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = TIMECHECK_SCREEN,
            multiple = true)
      })
  private static void timecheck(ExecutionContext ctx, MushObject player, Database db, int key) {
    boolean screen = key == 0 || (key & TIMECHECK_SCREEN) != 0;
    boolean clear = key == 0 || (key & TIMECHECK_RESET) != 0;
    boolean log =
        (key & TIMECHECK_LOG) != 0 && GameLog.enabled(db.config(), LogCategory.TIME_USAGE);
    int counted = 0;
    long total = 0;
    for (int n = 0; n < db.top(); n++) {
      long nanos = db.timeUsed(n);
      if (nanos == 0) {
        continue;
      }
      counted++;
      long msecs = nanos / 1_000_000;
      total += msecs;
      if (screen) {
        Notify.raw(ctx, player, "#" + n + "\t" + msecs);
      }
      if (log) {
        GameLog.at(db.config(), LogCategory.TIME_USAGE)
            .addKeyValue("object", "#" + n)
            .addKeyValue("millis", msecs)
            .log("time used");
      }
      if (clear) {
        db.clearTimeUsed(n);
      }
    }
    Instant now = db.clock().instant();
    long seconds = now.getEpochSecond() - db.timeCountFrom().getEpochSecond();
    if (screen) {
      Notify.raw(
          ctx,
          player,
          "Counted "
              + counted
              + " objects using "
              + total
              + " msecs over "
              + (int) seconds
              + " seconds.");
    }
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("objects", counted)
        .addKeyValue("millis", total)
        .addKeyValue("seconds", seconds)
        .log("@timecheck");
    if (clear) {
      db.setTimeCountFrom(now);
    }
  }
}
