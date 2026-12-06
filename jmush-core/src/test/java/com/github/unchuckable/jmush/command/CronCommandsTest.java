package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CronTable;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @cron}: what the oracle corpus ({@code commands-cron.json}) can't show -- entries running
 * when their minute comes, the day rules, {@code @daily} at {@code events_daily_hour}, inherited
 * {@code @daily}s found at startup, and destruction.
 */
class CronCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
  private MushObject clock;
  private CommandProcessor processor;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
    db.setClock(Clock.systemUTC().withZone(ZoneOffset.UTC));
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    MushObject god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .setPennies(1000)
            .addFlag(Flag.CONNECTED);
    clock =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Clock")
            .setType(ObjectType.THING)
            .setOwner(DbRef.of(2));
    for (MushObject x : List.of(room, god, player, clock)) {
      db.add(x);
    }
    for (MushObject x : List.of(god, player, clock)) {
      Locations.move(db, x, room.getDbRef());
    }
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
  }

  private List<String> type(String line) {
    ExecutionContext ctx = processor.typed(player, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(player.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  /** What the player hears when the cron check runs at {@code time} and the queue runs. */
  private List<String> runAt(LocalDateTime time) {
    long when = time.toEpochSecond(ZoneOffset.UTC);
    CronCommands.check(processor, when);
    db.queue().second(db, when); // do_second moves the object queue up
    List<ExecutionContext> ran = new ArrayList<>();
    new QueueRunner(processor).runTop(100, ran);
    List<String> out = new ArrayList<>();
    for (ExecutionContext ctx : ran) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(player.getDbRef())) {
          out.add(n.message());
        }
      }
    }
    return out;
  }

  private static AttributeDefinition attr(Database db, String name) {
    return db.attributes().getOrCreate(name).orElseThrow();
  }

  @Test
  void anEntryQueuesItsAttributeForTheObjectAtItsMinute() throws IOException {
    start("");
    clock.setAttribute(attr(db, "TICK"), "@pemit #2=tick from %! for %#");
    assertEquals(List.of("Cron entry added."), type("@cron clock/tick=30 12 * * *"));
    // Sunday, 2026-12-06
    assertEquals(List.of(), runAt(LocalDateTime.of(2026, 12, 6, 12, 29)));
    assertEquals(List.of("tick from #3 for #3"), runAt(LocalDateTime.of(2026, 12, 6, 12, 30)));
    // an empty attribute queues nothing
    clock.clearAttribute(attr(db, "TICK"));
    assertEquals(List.of(), runAt(LocalDateTime.of(2026, 12, 6, 12, 30)));
  }

  @Test
  void restrictedDaysMatchEitherFieldStarredOnesBoth() {
    CronTable table = new CronTable();
    AttributeDefinition a = BuiltinAttributes.DAILY;
    List<String> errors = new ArrayList<>();
    table.add(DbRef.of(1), a, "0 0 1 * 1", errors::add); // the 1st or a Monday
    table.add(DbRef.of(2), a, "0 0 1 * *", errors::add); // the 1st only
    table.add(DbRef.of(3), a, "0 0 * * 7", errors::add); // Sundays (7 is 0)
    table.add(DbRef.of(4), a, "*/20 0-23/12 * * *", errors::add);
    table.add(DbRef.of(5), a, "0 0 * */0 *", errors::add); // C hangs; only January here
    assertEquals(List.of(), errors);
    assertEquals(List.of(4), due(table, LocalDateTime.of(2026, 12, 8, 0, 40))); // a Tuesday
    assertEquals(List.of(4, 1), due(table, LocalDateTime.of(2026, 12, 7, 0, 0))); // a Monday
    assertEquals(List.of(4, 3), due(table, LocalDateTime.of(2026, 12, 6, 0, 0))); // a Sunday
    assertEquals(List.of(4, 2, 1), due(table, LocalDateTime.of(2026, 12, 1, 0, 0)));
    assertEquals(List.of(4), due(table, LocalDateTime.of(2026, 1, 1, 12, 20)));
    assertEquals(List.of(5, 4, 2, 1), due(table, LocalDateTime.of(2027, 1, 1, 0, 0)));
  }

  private static List<Integer> due(CronTable table, LocalDateTime time) {
    List<Integer> found = new ArrayList<>();
    for (CronTable.Entry e : table.due(time)) {
      found.add(e.object().number());
    }
    return found;
  }

  @Test
  void dailyRunsAtEventsDailyHourAndInheritedOnesAreFoundAtStartup() throws IOException {
    start("events_daily_hour 9\n");
    clock.setAttribute(BuiltinAttributes.DAILY, "@pemit #2=good morning");
    assertEquals(
        List.of("Clock(#3)/Daily: 0 9 * * *", "Matched 1 cron entry."), type("@crontab clock"));
    assertEquals(List.of("good morning"), runAt(LocalDateTime.of(2026, 12, 6, 9, 0)));
    // a child gets its own entry only at startup
    MushObject child =
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setName("Child")
            .setType(ObjectType.THING)
            .setOwner(DbRef.of(2))
            .setParent(clock.getDbRef());
    db.add(child);
    Locations.move(db, child, DbRef.of(0));
    assertEquals(List.of("Matched 0 cron entries."), type("@crontab child"));
    CronCommands.preloadDaily(db, child);
    CronCommands.preloadDaily(db, clock); // already there
    assertEquals(
        List.of(
            "Child(#4)/Daily: 0 9 * * *", "Clock(#3)/Daily: 0 9 * * *", "Matched 2 cron entries."),
        type("@crontab"));
    assertEquals(
        List.of("good morning", "good morning"), runAt(LocalDateTime.of(2026, 12, 7, 9, 0)));
  }

  @Test
  void destroyingAnObjectDropsItsEntries() throws IOException {
    start("");
    clock.setAttribute(attr(db, "TICK"), "think tick");
    type("@cron clock/tick=* * * * *");
    clock.setAttribute(BuiltinAttributes.DAILY, "think daily");
    assertEquals(2, db.cron().entries().size());
    type("@destroy clock");
    Destruction.dbck(processor.context(db.get(1)), null);
    assertEquals(0, db.cron().entries().size());
  }
}
