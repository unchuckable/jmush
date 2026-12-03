package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/**
 * {@code convtime()} as a real {@code mktime} build does it -- local time -- which the oracle can't
 * show (its build reads the string as UTC; see time-functions.json), and a fixed clock.
 */
class TimeFunctionsTest {

  private static final MushcodeParser PARSER = TestParsers.PARSER;

  private static String eval(String code) {
    Database db =
        new Database()
            .setClock(Clock.fixed(Instant.ofEpochSecond(1720000000L), ZoneId.of("Europe/Berlin")));
    ExecutionContext ctx =
        ExecutionContext.builder()
            .parser(PARSER)
            .database(db)
            .player(new MushObject().setName("P").setDbRef(DbRef.of(1)))
            .build();
    return PARSER.parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  void secsAndTimeReadTheClock() {
    assertEquals("1720000000|Wed Jul  3 11:46:40 2024", eval("secs()|[time()]"));
  }

  @Test
  void convtimeReadsLocalTime() {
    assertEquals("-3600", eval("convtime(Thu Jan 01 00:00:00 1970)"));
    assertEquals("1720000000", eval("convtime(Wed Jul 03 11:46:40 2024)"));
    assertEquals("1720000000", eval("convtime(convsecs(1720000000))"));
    assertEquals("1", eval("eq(convtime(time()),secs())"));
  }

  @Test
  void convtimeInTheSpringGapMovesForwardAndInTheAutumnOverlapTakesSummerTime() {
    // 02:30 doesn't exist on 2024-03-31 in Berlin: read with the winter offset, it's 03:30 CEST
    assertEquals("1711848600", eval("convtime(Sun Mar 31 02:30:00 2024)"));
    // 02:30 happens twice on 2024-10-27: the first time, still in summer time
    assertEquals("1729989000", eval("convtime(Sun Oct 27 02:30:00 2024)"));
  }

  @Test
  void convtimeYearsAndLeapDays() {
    assertEquals(
        eval("convtime(Fri Jan 01 00:00:00 1999)"), eval("convtime(Fri Jan 01 00:00:00 99)"));
    assertEquals(
        eval("convtime(Sat Jan 01 00:00:00 2000)"), eval("convtime(Sat Jan 01 00:00:00 100)"));
    assertEquals(
        eval("convtime(Mon Jan 01 00:00:00 1900)"), eval("convtime(Mon Jan 01 00:00:00 0)"));
    assertEquals("951778800", eval("convtime(Tue Feb 29 00:00:00 2000)"));
    assertEquals("-1", eval("convtime(Mon Feb 29 00:00:00 2100)"));
    assertEquals("-1", eval("convtime(Mon Feb 29 00:00:00 1900)"));
  }

  @Test
  void convtimeParsingQuirks() {
    // the weekday isn't checked, fields are atoi'd, and words after the year are ignored
    assertEquals("1720000000", eval("convtime(%b%bXyz jul 03 11x:46:40 2024 trailing)"));
    assertEquals("-1", eval("convtime(Jul 03 11:46:40 2024)"));
  }
}
