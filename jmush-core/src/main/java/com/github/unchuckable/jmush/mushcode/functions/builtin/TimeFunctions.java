package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
  @MushFunction(name = "secs")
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
   * do_convtime}'s rules, below).
   */
  @MushFunction(name = "convtime")
  public static Value convtime(ExecutionContext ctx, Value text) {
    OptionalLong seconds = ctimeSeconds(ctx.database(), text.asString());
    return Value.of(seconds.isPresent() ? Long.toString(seconds.getAsLong()) : "-1");
  }

  /**
   * {@code do_convtime} and {@code mktime}: a {@code ctime()}-style time as seconds since the epoch,
   * read as the database clock's local time; empty if it doesn't parse. Also for modules ({@code
   * @mail}'s message ages and expiry, which C reads with {@code timelocal}).
   */
  public static OptionalLong ctimeSeconds(Database db, String text) {
    LocalDateTime local = doConvtime(db, text);
    if (local == null) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(
        ZonedDateTime.ofLocal(local, db.clock().getZone(), null).toEpochSecond());
  }

  private static final String[] MONTHS = {
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
  };

  // C's SBUF_SIZE - 1: do_convtime works on a 63-character copy
  private static final int SBUF_LIMIT = Lbuf.SBUF_SIZE - 1;

  /** A cursor over the copy, with C's {@code get_substr}: cut at a space and skip the run. */
  private static final class Cursor {
    private final String s;
    private int pos;

    Cursor(String s, int pos) {
      this.s = s;
      this.pos = pos;
    }

    /** The text up to the next space (or all of it), and moves past the spaces; null: no space. */
    String token() {
      int space = s.indexOf(' ', pos);
      if (space < 0) {
        return null;
      }
      String token = s.substring(pos, space);
      pos = space + 1;
      while (pos < s.length() && s.charAt(pos) == ' ') {
        pos++;
      }
      return token;
    }

    String rest() {
      return s.substring(pos);
    }
  }

  /**
   * {@code do_convtime}: the local date and time, or null. Its rules: leading spaces go; the first
   * word must be 3 characters -- a weekday (not checked) followed by a month, or a month only when
   * everything after it is (C compares the month table against the rest of the string there); a day
   * valid for the month; {@code hh:mm:ss} in range, a zero field written with a leading {@code 0};
   * then a year (a year above 100 is a full year, up to 100 years since 1900, none before 1900).
   * Fields are {@code atoi}s, so trailing junk in a field is ignored, and words after the year too.
   * C's own day-per-month table and leap rule agree with {@link LocalDateTime}'s validation for
   * every year it accepts, so that does the checking.
   */
  private static LocalDateTime doConvtime(Database db, String str) {
    int start = 0;
    while (start < str.length() && str.charAt(start) == ' ') {
      start++;
    }
    String buf = str.substring(start, Math.min(str.length(), start + SBUF_LIMIT));
    Cursor c = new Cursor(buf, 0);
    String first = c.token();
    if (first == null || first.length() != 3) {
      return null;
    }
    int month = monthIndex(db, c.rest());
    if (month < 0) {
      String name = c.token();
      if (name == null || name.length() != 3) {
        return null;
      }
      month = monthIndex(db, name);
      if (month < 0) {
        return null;
      }
    }
    String dayText = c.token();
    int day = dayText == null ? 0 : CNumbers.atoi(dayText);
    if (day < 1) {
      return null;
    }
    String clock = c.rest();
    int colon = clock.indexOf(':');
    if (colon < 0) {
      return null;
    }
    int hour = clockField(clock.substring(0, colon), 23);
    clock = clock.substring(colon + 1);
    colon = clock.indexOf(':');
    if (hour < 0 || colon < 0) {
      return null;
    }
    int minute = clockField(clock.substring(0, colon), 59);
    Cursor rest = new Cursor(clock.substring(colon + 1), 0);
    String secondText = rest.token();
    int second = secondText == null ? -1 : clockField(secondText, 59);
    if (minute < 0 || second < 0) {
      return null;
    }
    String yearText = rest.rest();
    int space = yearText.indexOf(' ');
    if (space >= 0) {
      yearText = yearText.substring(0, space);
    }
    int year = CNumbers.atoi(yearText); // years since 1900, or a full year above 100
    if (year == 0 && !startsWithZero(yearText)) {
      return null;
    }
    if (year > 100) {
      year -= 1900;
    }
    if (year < 0) {
      return null;
    }
    try {
      return LocalDateTime.of(year + 1900, month + 1, day, hour, minute, second);
    } catch (DateTimeException e) {
      return null; // a day past the month's end, Feb 29 outside a leap year
    }
  }

  /** One clock field: {@code atoi} in 0 to {@code max}, a zero only if written starting with 0. */
  private static int clockField(String text, int max) {
    int value = CNumbers.atoi(text);
    if (value < 0 || value > max || (value == 0 && !startsWithZero(text))) {
      return -1;
    }
    return value;
  }

  private static boolean startsWithZero(String text) {
    int i = CLocale.skipSpace(text, 0);
    return i < text.length() && text.charAt(i) == '0';
  }

  /** The month (0-11) {@code string_compare} finds {@code name} equal to, or -1. */
  private static int monthIndex(Database db, String name) {
    for (int i = 0; i < MONTHS.length; i++) {
      if (NameMatching.stringCompare(db.text(), MONTHS[i], name)) {
        return i;
      }
    }
    return -1;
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
  @MushFunction(name = "restarts")
  public static Value restarts(ExecutionContext ctx) {
    return Value.ofInt(ctx.database().restarts());
  }
}
