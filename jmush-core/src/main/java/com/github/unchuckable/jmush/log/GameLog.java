package com.github.unchuckable.jmush.log;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectNames;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.slf4j.spi.NOPLoggingEventBuilder;

/**
 * The server's log entries (see DESIGN.md's logging decision): SLF4J events in a {@link
 * LogCategory}, which the {@code log} directive switches (live, so {@code @admin log} applies at
 * once) and Logback then routes. Who and what an entry is about go in as key-values ({@link
 * #object}), not into the message:
 *
 * <pre>
 * GameLog.at(config, LogCategory.LOGINS)
 *     .addKeyValue("player", GameLog.object(player))
 *     .log("connected");
 * </pre>
 *
 * A switched-off category returns a builder that does nothing; code on a hot path checks {@link
 * #enabled} first so it builds nothing.
 */
public final class GameLog {

  private GameLog() {}

  /** Whether {@code category} is logged: switched on by {@code log} and enabled at INFO. */
  public static boolean enabled(MushConfig config, LogCategory category) {
    return enabled(config, category, Level.INFO);
  }

  /** Whether {@code category} is logged at {@code level}. */
  public static boolean enabled(MushConfig config, LogCategory category, Level level) {
    return switchedOn(config, category) && category.logger().isEnabledForLevel(level);
  }

  private static boolean switchedOn(MushConfig config, LogCategory category) {
    return category == LogCategory.SERVER || (config.logEvents() & category.bit()) != 0;
  }

  /** An INFO entry in {@code category}, or nothing if it's switched off. */
  public static LoggingEventBuilder at(MushConfig config, LogCategory category) {
    return at(config, category, Level.INFO);
  }

  /** An entry at {@code level} in {@code category}, or nothing if it's switched off. */
  public static LoggingEventBuilder at(MushConfig config, LogCategory category, Level level) {
    return switchedOn(config, category)
        ? category.logger().atLevel(level)
        : NOPLoggingEventBuilder.singleton();
  }

  /** An object as a log value: {@code Name(#12)}, or just the dbref for a missing one. */
  public static String object(MushObject object) {
    if (object == null) {
      return "#-1";
    }
    return ObjectNames.withDbRef(object);
  }

  /** A dbref as a log value. */
  public static String object(DbRef ref) {
    return "#" + ref.number();
  }
}
