package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * {@code timer.c}'s cron table ({@code cron_head}): which attributes run when, as {@code @cron}
 * makes them and {@code @daily} values imply. Newest entry first, as C links them. Not saved, as in
 * C: {@code @daily} entries are rebuilt at startup ({@code process_preload}), {@code @cron} ones
 * are lost.
 */
public final class CronTable {

  private static final int FIRST_MINUTE = 0;
  private static final int LAST_MINUTE = 59;
  private static final int FIRST_HOUR = 0;
  private static final int LAST_HOUR = 23;
  private static final int FIRST_DOM = 1;
  private static final int LAST_DOM = 31;
  private static final int FIRST_MONTH = 1;
  private static final int LAST_MONTH = 12;
  // 0 and 7 are both Sunday
  private static final int FIRST_DOW = 0;
  private static final int LAST_DOW = 7;

  private static final int DOM_STAR = 0x01;
  private static final int DOW_STAR = 0x02;

  /** One {@code cron_entry}: the time string as given, and its five bit sets (zero-based). */
  public static final class Entry {
    private final DbRef object;
    private final AttributeDefinition attribute;
    private final String text;
    private long minute;
    private long hour;
    private long dom;
    private long month;
    private long dow;
    private int flags;

    private Entry(DbRef object, AttributeDefinition attribute, String text) {
      this.object = object;
      this.attribute = attribute;
      this.text = text;
    }

    /** The object whose attribute runs. */
    public DbRef object() {
      return object;
    }

    /** The attribute that runs. */
    public AttributeDefinition attribute() {
      return attribute;
    }

    /** The time string as {@code @cron} got it ({@code cronstr}). */
    public String text() {
      return text;
    }

    /**
     * {@code check_cron}'s test: minute, hour and month match, and a day does -- both day fields if
     * either was {@code *}, else either one, as Vixie cron.
     */
    public boolean matches(LocalDateTime time) {
      int weekday = time.getDayOfWeek().getValue() % 7; // tm_wday: Sunday is 0
      boolean dayOfWeek = bit(dow, weekday - FIRST_DOW);
      boolean dayOfMonth = bit(dom, time.getDayOfMonth() - FIRST_DOM);
      return bit(minute, time.getMinute() - FIRST_MINUTE)
          && bit(hour, time.getHour() - FIRST_HOUR)
          && bit(month, time.getMonthValue() - FIRST_MONTH)
          && ((flags & (DOM_STAR | DOW_STAR)) != 0
              ? dayOfWeek && dayOfMonth
              : dayOfWeek || dayOfMonth);
    }

    private static boolean bit(long bits, int n) {
      return (bits & (1L << n)) != 0;
    }
  }

  /** What {@link #add} did ({@code call_cron}'s 1, 0 and -1). */
  public enum Result {
    ADDED,
    SYNTAX_ERROR,
    EXISTS
  }

  private final List<Entry> entries = new ArrayList<>();

  /** Every entry, newest first; an unmodifiable view. */
  public List<Entry> entries() {
    return Collections.unmodifiableList(entries);
  }

  /**
   * {@code call_cron}: adds an entry running {@code attribute} on {@code object} at {@code timestr}
   * ({@code <min> <hour> <day of month> <month> <day of week>}, each a comma list of numbers,
   * {@code a-b} ranges and {@code *}, with an optional {@code /step}), unless the same one exists.
   * Fields missing before the day of week are a syntax error; anything else C's parser doesn't
   * understand is reported to {@code errors} ("Cron parse error at: ...") and leaves the field's
   * later items unset, but the entry is still made, as in C.
   */
  public Result add(
      DbRef object, AttributeDefinition attribute, String timestr, Consumer<String> errors) {
    for (Entry e : entries) {
      if (e.object.equals(object) && e.attribute == attribute && e.text.equals(timestr)) {
        return Result.EXISTS;
      }
    }
    Entry entry = new Entry(object, attribute, timestr);
    Parser p = new Parser(timestr, errors);
    p.pos = CLocale.skipSpace(timestr, 0);
    boolean error = false;
    entry.minute = p.list(FIRST_MINUTE, LAST_MINUTE);
    if (p.atEnd()) {
      error = true;
    } else {
      entry.hour = p.list(FIRST_HOUR, LAST_HOUR);
      error = p.atEnd();
    }
    if (!error) {
      if (p.peek() == '*') {
        entry.flags |= DOM_STAR;
      }
      entry.dom = p.list(FIRST_DOM, LAST_DOM);
      error = p.atEnd();
    }
    if (!error) {
      entry.month = p.list(FIRST_MONTH, LAST_MONTH);
      error = p.atEnd();
    }
    if (!error) {
      if (p.peek() == '*') {
        entry.flags |= DOW_STAR;
      }
      entry.dow = p.list(FIRST_DOW, LAST_DOW);
    }
    if (error) {
      return Result.SYNTAX_ERROR;
    }
    // Sundays can be either 0 or 7
    if ((entry.dow & 1L) != 0 || (entry.dow & (1L << 7)) != 0) {
      entry.dow |= 1L | (1L << 7);
    }
    entries.add(0, entry);
    return Result.ADDED;
  }

  /**
   * {@code cron_clr}: removes {@code object}'s entries for {@code attribute} ({@code null}: all of
   * them); how many there were.
   */
  public int clear(DbRef object, AttributeDefinition attribute) {
    int count = 0;
    for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
      Entry e = it.next();
      if (e.object.equals(object) && (attribute == null || e.attribute == attribute)) {
        it.remove();
        count++;
      }
    }
    return count;
  }

  /** The entries due at {@code time} (local time, to the minute), in table order. */
  public List<Entry> due(LocalDateTime time) {
    List<Entry> found = new ArrayList<>();
    for (Entry e : entries) {
      if (e.matches(time)) {
        found.add(e);
      }
    }
    return found;
  }

  /** {@code parse_cronlist} over one time string. */
  private static final class Parser {
    private final String s;
    private final Consumer<String> errors;
    private int pos;

    Parser(String s, Consumer<String> errors) {
      this.s = s;
      this.errors = errors;
    }

    boolean atEnd() {
      return pos >= s.length();
    }

    char peek() {
      return atEnd() ? '\0' : s.charAt(pos);
    }

    private int number() {
      int start = pos;
      while (!atEnd() && CLocale.isDigit(s.charAt(pos))) {
        pos++;
      }
      // atoi() of the rest: the digits run, wrapping like C
      return CNumbers.atoi(s, start, pos);
    }

    /**
     * One field: its bits (bit 0 = {@code low}), leaving {@code pos} at the next field. A step of 0
     * sets only the first number -- C loops forever there (a listed divergence).
     */
    long list(int low, int high) {
      long bits = 0;
      while (!atEnd() && !CLocale.isSpace(peek())) {
        long begin;
        long end;
        if (peek() == '*') {
          begin = low;
          end = high;
          pos++;
        } else if (CLocale.isDigit(peek())) {
          begin = number();
          if (peek() != '-') {
            end = begin;
          } else {
            pos++;
            end = number();
          }
        } else {
          errors.accept("Cron parse error at: " + s.substring(pos));
          break;
        }
        long step = 1;
        if (peek() == '/') {
          pos++;
          step = number();
        }
        if (step == 0) {
          // i += 0: C sets n_begin and never gets out of the loop
          if (begin <= end && begin >= low && begin <= high) {
            bits |= 1L << (begin - low);
          }
        } else if (step > 0) {
          long first = begin;
          if (first < low) {
            first += ((low - first + step - 1) / step) * step;
          }
          for (long i = first; i <= Math.min(end, high); i += step) {
            bits |= 1L << (i - low);
          }
        }
        if (peek() == ',') {
          pos++;
        } else {
          break;
        }
      }
      // trailing garbage, then the spaces before the next field
      while (!atEnd() && !CLocale.isSpace(peek())) {
        pos++;
      }
      while (!atEnd() && CLocale.isSpace(peek())) {
        pos++;
      }
      return bits;
    }
  }
}
