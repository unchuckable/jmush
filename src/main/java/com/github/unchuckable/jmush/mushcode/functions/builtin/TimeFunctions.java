package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.Locale;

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

  /** {@code ctime()} without its newline: {@code Www Mmm dd hh:mm:ss yyyy}, day space-padded. */
  static String ctime(Instant instant, ZoneId zone) {
    ZonedDateTime t = instant.atZone(zone);
    return String.format(
        Locale.ROOT,
        "%s %s%3d %02d:%02d:%02d %d",
        t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ROOT),
        t.getMonth().getDisplayName(TextStyle.SHORT, Locale.ROOT),
        t.getDayOfMonth(),
        t.getHour(),
        t.getMinute(),
        t.getSecond(),
        t.getYear());
  }

  /** {@code secs()}: the command's time in seconds since the epoch. */
  @MushFunction(name = "secs")
  public static Value secs(ExecutionContext ctx) {
    return Value.of(Long.toString(ctx.command().now(ctx.database().clock()).getEpochSecond()));
  }

  /** {@code time()}: the command's time as {@code ctime()} text. */
  @MushFunction(name = "time")
  public static Value time(ExecutionContext ctx) {
    return Value.of(ctime(ctx.command().now(ctx.database().clock()), zone(ctx)));
  }

  /**
   * {@code convsecs(secs)}: {@code secs} ({@code atol}) as {@code ctime()} text. Past the years
   * Java can represent (about a billion either way) it's empty; C's {@code ctime} gives up too,
   * though later, and the server then crashes on its null result.
   */
  @MushFunction(name = "convsecs")
  public static Value convsecs(ExecutionContext ctx, Value secs) {
    try {
      return Value.of(ctime(Instant.ofEpochSecond(atol(secs.asString())), zone(ctx)));
    } catch (DateTimeException e) {
      return Value.of("");
    }
  }

  /** C's {@code atol} ({@code strtol}, base 10, saturating at the {@code long} range). */
  static long atol(String s) {
    int i = 0;
    int n = s.length();
    while (i < n && BuiltinSupport.isSpace(s.charAt(i))) {
      i++;
    }
    boolean negative = false;
    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    long value = 0;
    for (; i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9'; i++) {
      int digit = s.charAt(i) - '0';
      if (value > (Long.MAX_VALUE - digit) / 10) {
        return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
      }
      value = value * 10 + digit;
    }
    return negative ? -value : value;
  }

  /**
   * {@code convtime(text)}: a {@code ctime()}-style time ({@code [Www] Mmm dd hh:mm:ss yyyy}) as
   * seconds since the epoch, read as local time; {@code -1} if it doesn't parse ({@code
   * do_convtime}'s rules, below).
   */
  @MushFunction(name = "convtime")
  public static Value convtime(ExecutionContext ctx, Value text) {
    int[] tm = doConvtime(ctx, text.asString());
    if (tm == null) {
      return Value.of("-1");
    }
    try {
      LocalDateTime local = LocalDateTime.of(tm[5] + 1900, tm[4] + 1, tm[3], tm[2], tm[1], tm[0]);
      return Value.of(Long.toString(ZonedDateTime.ofLocal(local, zone(ctx), null).toEpochSecond()));
    } catch (DateTimeException e) {
      return Value.of("-1");
    }
  }

  private static final String[] MONTHS = {
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
  };

  private static final int[] DAYS = {31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};

  // C's SBUF_SIZE - 1: do_convtime works on a 63-character copy
  private static final int SBUF_LIMIT = 63;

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
   * {@code do_convtime}: {@code {sec, min, hour, mday, mon, year-1900}}, or null. Its rules:
   * leading spaces go; the first word must be 3 characters -- a weekday (not checked) followed by a
   * month, or a month only when everything after it is (C compares the month table against the rest
   * of the string there); a day valid for the month (Feb 29 only in leap years); {@code hh:mm:ss}
   * in range, a zero field written with a leading {@code 0}; then a year (a year above 100 is a
   * full year, up to 100 years since 1900). Fields are {@code atoi}s, so trailing junk in a field
   * is ignored, and words after the year too.
   */
  private static int[] doConvtime(ExecutionContext ctx, String str) {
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
    String rest = c.rest();
    int month = monthIndex(ctx, rest);
    if (month == 12) {
      String name = c.token();
      if (name == null || name.length() != 3) {
        return null;
      }
      month = monthIndex(ctx, name);
      if (month == 12) {
        return null;
      }
    }
    int[] tm = new int[6];
    tm[4] = month;
    String day = c.token();
    if (day == null || (tm[3] = Value.of(day).atoi()) < 1 || tm[3] > DAYS[month]) {
      return null;
    }
    String clock = c.rest();
    int colon = clock.indexOf(':');
    if (colon < 0) {
      return null;
    }
    String hours = clock.substring(0, colon);
    if (!field(hours, 23, tm, 2)) {
      return null;
    }
    clock = clock.substring(colon + 1);
    colon = clock.indexOf(':');
    if (colon < 0) {
      return null;
    }
    if (!field(clock.substring(0, colon), 59, tm, 1)) {
      return null;
    }
    Cursor secs = new Cursor(clock.substring(colon + 1), 0);
    String seconds = secs.token();
    if (seconds == null || !field(seconds, 59, tm, 0)) {
      return null;
    }
    String year = secs.rest();
    int space = year.indexOf(' ');
    if (space >= 0) {
      year = year.substring(0, space);
    }
    tm[5] = Value.of(year).atoi();
    if (tm[5] == 0 && !startsWithZero(year)) {
      return null;
    }
    if (tm[5] > 100) {
      tm[5] -= 1900;
    }
    if (tm[5] < 0) {
      return null;
    }
    int y = tm[5];
    boolean leap = y % 400 == 100 || (y % 100 != 0 && y % 4 == 0);
    if (tm[3] == 29 && month == 1 && !leap) {
      return null;
    }
    return tm;
  }

  /** One clock field: {@code atoi} in 0 to {@code max}, a zero only if written starting with 0. */
  private static boolean field(String text, int max, int[] tm, int slot) {
    int value = Value.of(text).atoi();
    if (value < 0 || value > max) {
      return false;
    }
    if (value == 0 && !startsWithZero(text)) {
      return false;
    }
    tm[slot] = value;
    return true;
  }

  private static boolean startsWithZero(String text) {
    int i = 0;
    while (i < text.length() && BuiltinSupport.isSpace(text.charAt(i))) {
      i++;
    }
    return i < text.length() && text.charAt(i) == '0';
  }

  /** The month {@code string_compare} finds {@code name} equal to, or 12. */
  private static int monthIndex(ExecutionContext ctx, String name) {
    for (int i = 0; i < 12; i++) {
      if (NameMatching.stringCompare(ctx.database().text(), MONTHS[i], name)) {
        return i;
      }
    }
    return 12;
  }

  /** {@code starttime()}: when the server started, as {@code ctime()} text. */
  @MushFunction(name = "starttime")
  public static Value starttime(ExecutionContext ctx) {
    return Value.of(ctime(ctx.database().startTime(), zone(ctx)));
  }

  /** {@code restarttime()}: when the server last restarted, as {@code ctime()} text. */
  @MushFunction(name = "restarttime")
  public static Value restarttime(ExecutionContext ctx) {
    return Value.of(ctime(ctx.database().restartTime(), zone(ctx)));
  }

  /** {@code restarts()}: how many times the server has restarted. */
  @MushFunction(name = "restarts")
  public static Value restarts(ExecutionContext ctx) {
    return Value.ofInt(ctx.database().restarts());
  }
}
