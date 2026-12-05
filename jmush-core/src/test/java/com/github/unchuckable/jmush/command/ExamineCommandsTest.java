package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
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
 * {@link ExamineCommands}: what the oracle corpus ({@code commands-examine.json}) can't show --
 * {@code examine/debug} prints raw dbref numbers, which differ between the oracle and jmush.
 */
class ExamineCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
  private MushObject other;
  private MushObject god;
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
    god =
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
    god.addFlag(Flag.CONNECTED).addFlag(Flag.WIZARD);
    ExecutionContext ctx = processor.typed(god, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(god.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  @Test
  void debugShowsTheRawFieldsAndEveryAttribute() throws IOException {
    start("");
    MushObject exit = db.get(DbRef.of(4));
    exit.setAttribute(BuiltinAttributes.SUCC, "You go north.");
    assertEquals(
        List.of(
            "Number  = 4",
            "Name    = North;n",
            "Location= -1",
            "Contents= -1",
            "Exits   = 0",
            "Link    = -1",
            "Next    = -1",
            "Owner   = 2",
            "Pennies = 0",
            "Zone    = -1",
            "Flags   = Type: EXIT Flags:",
            "Powers  = Powers:",
            "Lock    = *UNLOCKED*",
            "Attr list: Succ ",
            Ansi.ESC + "[1mSucc:" + Ansi.ESC + "[0m You go north."),
        type("examine/debug #4"));
  }

  @Test
  void debugIsForWizards() throws IOException {
    start("");
    god.addFlag(Flag.CONNECTED);
    player.addFlag(Flag.CONNECTED);
    ExecutionContext ctx = processor.typed(player, "examine/debug #4");
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      out.add(n.message());
    }
    assertEquals(List.of("Permission denied."), out);
  }
}
