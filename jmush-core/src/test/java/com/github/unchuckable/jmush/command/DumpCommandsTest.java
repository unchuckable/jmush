package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code @dbclean}'s effect on the attribute names, which softcode can't see. */
class DumpCommandsTest {

  @Test
  void dbcleanForgetsUnusedNamesAndNeverReusesTheirNumbers() {
    Database db = new Database();
    Players.makeMinimal(db);
    CommandProcessor processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    MushObject god = db.get(Database.GOD);
    // the broadcasts go to connected players
    god.addFlag(Flag.CONNECTED);
    processor.typed(god, "@create Box");
    processor.typed(god, "&first box=1");
    processor.typed(god, "&second box=2");
    processor.typed(god, "&third box=3");
    processor.typed(god, "&second box");
    int third = db.attributes().byName("THIRD").orElseThrow().id();

    ExecutionContext ctx = processor.typed(god, "@dbclean");
    assertEquals(
        List.of(
            "GAME: Cleaning database. Game may freeze for a few minutes.",
            "GAME: Database cleaning complete."),
        ctx.command().notifications().stream().map(n -> n.message()).toList());
    List<String> names =
        db.attributes().userDefinitions().stream().map(AttributeDefinition::name).toList();
    assertEquals(List.of("FIRST", "THIRD"), names);
    assertEquals(third, db.attributes().byName("THIRD").orElseThrow().id());
    // a new name takes the next number, not SECOND's
    processor.typed(god, "&fourth box=4");
    assertTrue(db.attributes().byName("FOURTH").orElseThrow().id() > third);
  }
}
