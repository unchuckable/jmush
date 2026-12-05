package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ItemCommands}: what the oracle corpus ({@code commands-objects.json}) can't show -- the
 * oracle's world players carry leftovers, so carried exits are checked here, and configuration.
 */
class ItemCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
  private MushObject other;
  private CommandProcessor processor;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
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
            .setPennies(1000);
    other =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Other")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(3))
            .setPennies(50);
    MushObject exit =
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setName("North;n")
            .setType(ObjectType.EXIT)
            .setOwner(DbRef.of(2));
    for (MushObject x : List.of(room, god, player, other, exit)) {
      db.add(x);
    }
    for (MushObject x : List.of(god, player, other)) {
      Locations.move(db, x, room.getDbRef());
    }
    Locations.addExit(room, exit);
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

  @Test
  void inventoryListsCarriedExitsByTheirFirstName() throws IOException {
    start("");
    assertEquals(List.of("Exit taken."), type("get north"));
    assertEquals(
        List.of(
            "You aren't carrying anything.",
            "Exits:",
            "North" + Ansi.ESC + "[0m  ",
            "You have 1000 pennies."),
        type("inventory"));
  }

  @Test
  void moneyGivenToAPlayerStopsAtTheEarnLimit() throws IOException {
    start("earn_limit 100\n");
    assertEquals(List.of("That player doesn't need that many pennies!"), type("give Other=51"));
    assertEquals(List.of("You give 50 pennies to Other."), type("give Other=50").subList(0, 1));
    assertEquals(100, other.getPennies());
  }
}
