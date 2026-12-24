package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.OptionalLong;

/**
 * Time functions: {@code secs}, {@code time}, {@code convsecs}, {@code convtime}, {@code
 * starttime}, {@code restarttime}, {@code restarts}. Times come from the database's {@link
 * java.time.Clock}, read once per command as C's {@code mudstate.now}; text is C's {@code ctime()}
 * format ({@code Thu Jan 1 01:00:00 1970}) in the clock's zone, C's local time.
 *
 * <p>{@code convtime} reads its string as local time, as C's {@code mktime} does. The oracle build
 * differs: its {@code configure} didn't detect {@code mktime} on a modern compiler, so it uses
 * {@code compat.c}'s replacement, which reads the string as UTC -- see DESIGN.md.
 */
public final class TimeFunctions {

  private TimeFunctions() {
    // static provider class, do not instantiate
  }

  private static ZoneId zone(ExecutionContext ctx) {
    return ctx.database().clock().getZone();
  }

  /** {@code secs()}: the command's time in seconds since the epoch. */
  @MushFunction(name = "secs", returns = ResultKind.NUMBER)
  public static Value secs(ExecutionContext ctx) {
    return Value.of(Long.toString(ctx.command().now(ctx.database().clock()).getEpochSecond()));
  }

  /** {@code time()}: the command's time as {@code ctime()} text. */
  @MushFunction(name = "time")
  public static Value time(ExecutionContext ctx) {
    return Value.of(CTime.ctime(ctx.command().now(ctx.database().clock()), zone(ctx)));
  }

  /**
   * {@code convsecs(secs)}: {@code secs} ({@code atol}) as {@code ctime()} text. Past the years
   * Java can represent (about a billion either way) it's empty; C's {@code ctime} gives up too,
   * though later, and the server then crashes on its null result.
   */
  @MushFunction(name = "convsecs")
  public static Value convsecs(ExecutionContext ctx, Value secs) {
    try {
      return Value.of(
          CTime.ctime(Instant.ofEpochSecond(CNumbers.strtol(secs.asString())), zone(ctx)));
    } catch (DateTimeException e) {
      return Value.of("");
    }
  }

  /**
   * {@code convtime(text)}: a {@code ctime()}-style time ({@code [Www] Mmm dd hh:mm:ss yyyy}) as
   * seconds since the epoch, read as local time; {@code -1} if it doesn't parse ({@code
   * do_convtime}'s rules, {@link CTime#seconds}).
   */
  @MushFunction(name = "convtime", returns = ResultKind.NUMBER)
  public static Value convtime(ExecutionContext ctx, Value text) {
    OptionalLong seconds = CTime.seconds(ctx.database(), text.asString());
    return Value.of(seconds.isPresent() ? Long.toString(seconds.getAsLong()) : "-1");
  }

  /** {@code starttime()}: when the server started, as {@code ctime()} text. */
  @MushFunction(name = "starttime")
  public static Value starttime(ExecutionContext ctx) {
    return Value.of(CTime.ctime(ctx.database().startTime(), zone(ctx)));
  }

  /** {@code restarttime()}: when the server last restarted, as {@code ctime()} text. */
  @MushFunction(name = "restarttime")
  public static Value restarttime(ExecutionContext ctx) {
    return Value.of(CTime.ctime(ctx.database().restartTime(), zone(ctx)));
  }

  /** {@code restarts()}: how many times the server has restarted. */
  @MushFunction(name = "restarts", returns = ResultKind.NUMBER)
  public static Value restarts(ExecutionContext ctx) {
    return Value.ofInt(ctx.database().restarts());
  }
}
