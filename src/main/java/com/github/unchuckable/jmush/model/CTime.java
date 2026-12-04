package com.github.unchuckable.jmush.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.Locale;

/** C's {@code ctime()} text, which softcode and attributes like {@code Last} show. */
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
}
