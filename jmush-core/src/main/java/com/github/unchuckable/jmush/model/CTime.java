package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * C's {@code ctime()} text, which softcode and attributes like {@code Last} show, and {@code
 * do_convtime}'s reading of it.
 */
public final class CTime {

  private CTime() {
    // static helpers, do not instantiate
  }

  /** {@code ctime()} without its newline: {@code Www Mmm dd hh:mm:ss yyyy}, day space-padded. */
  public static String ctime(Instant instant, ZoneId zone) {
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

  /**
   * {@code do_convtime} and {@code mktime}: a {@code ctime()}-style time as seconds since the
   * epoch, read as the database clock's local time; empty if it doesn't parse -- {@code
   * convtime()}, and {@code @mail}'s message ages and expiry, which C reads with {@code timelocal}.
   */
  public static OptionalLong seconds(Database db, String text) {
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
  private static final int SBUF_LIMIT = CBuffers.SBUF_SIZE - 1;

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
}
