package com.github.unchuckable.jmush.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The {@code log} directive switches categories; entries carry their subjects as key-values. */
class GameLogTest {

  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private Database db;
  private CommandProcessor processor;
  private MushObject god;

  @BeforeEach
  void setUp() {
    appender.start();
    for (LogCategory category : LogCategory.values()) {
      Logger logger = (Logger) category.logger();
      logger.setLevel(Level.INFO);
      logger.addAppender(appender);
    }
    db = new Database();
    Players.makeMinimal(db);
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    god = db.get(Database.GOD);
  }

  @AfterEach
  void tearDown() {
    for (LogCategory category : LogCategory.values()) {
      Logger logger = (Logger) category.logger();
      logger.detachAppender(appender);
      logger.setLevel(null);
    }
  }

  private List<ILoggingEvent> in(LogCategory category) {
    return appender.list.stream()
        .filter(e -> e.getLoggerName().equals(category.logger().getName()))
        .toList();
  }

  private static String value(ILoggingEvent event, String key) {
    return event.getKeyValuePairs().stream()
        .filter(kv -> kv.key.equals(key))
        .map(kv -> String.valueOf(kv.value))
        .findFirst()
        .orElse(null);
  }

  @Test
  void badCommandsAreLoggedOnlyWhenSwitchedOn() {
    assertFalse(GameLog.enabled(db.config(), LogCategory.BAD_COMMANDS));
    processor.typed(god, "xyzzy");
    assertEquals(List.of(), in(LogCategory.BAD_COMMANDS));

    processor.typed(god, "@admin log=bad_commands");
    // config changes are logged by default
    ILoggingEvent admin = in(LogCategory.CONFIG_CHANGES).get(0);
    assertEquals("log", value(admin, "directive"));
    assertEquals("Wizard(#1)", value(admin, "player"));

    assertTrue(GameLog.enabled(db.config(), LogCategory.BAD_COMMANDS));
    processor.typed(god, "xyzzy plugh");
    ILoggingEvent bad = in(LogCategory.BAD_COMMANDS).get(0);
    assertEquals("xyzzy plugh", value(bad, "command"));
    assertEquals("Limbo(#0)", value(bad, "location"));
  }

  @Test
  void everyCommandWhenAllCommandsIsOn() {
    processor.typed(god, "@admin log=all_commands");
    processor.typed(god, "think hi");
    // the @admin itself started before the switch
    assertEquals(
        List.of("think hi"),
        in(LogCategory.ALL_COMMANDS).stream().map(e -> value(e, "command")).toList());
  }

  @Test
  void serverEntriesCannotBeSwitchedOff() {
    processor.typed(god, "@admin log=!wizard !security");
    processor.typed(god, "@logrotate");
    assertEquals(1, in(LogCategory.SERVER).size());
    Players.create(db, "Bob", "secret", false, message -> {});
    processor.typed(god, "@newpassword bob=other");
    assertEquals(List.of(), in(LogCategory.WIZARD));
  }

  @Test
  void objectsAreNamedWithTheirDbrefs() {
    assertEquals("Wizard(#1)", GameLog.object(god));
    assertEquals("#-1", GameLog.object((MushObject) null));
  }
}
