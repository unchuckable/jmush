package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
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
 * {@link MoveCommands} and {@link Looking}: what the oracle corpus ({@code commands-movement.json})
 * can't show -- configuration the oracle doesn't use and TRANSPARENT rooms.
 */
class MoveCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject room;
  private MushObject yard;
  private MushObject player;
  private CommandProcessor processor;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
    room =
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
    yard =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Yard")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(3))
            .setLink(DbRef.of(2))
            .addFlag(Flag.CONNECTED);
    MushObject exit =
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setName("Out;o")
            .setType(ObjectType.EXIT)
            .setOwner(DbRef.of(1))
            .setLocation(yard.getDbRef());
    MushObject widget =
        new MushObject()
            .setDbRef(DbRef.of(5))
            .setName("Widget")
            .setOwner(DbRef.of(3))
            .setLink(DbRef.of(0));
    for (MushObject x : List.of(room, god, yard, player, exit, widget)) {
      db.add(x);
    }
    Locations.addExit(room, exit);
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    room.setAttribute(BuiltinAttributes.DESC, AttributeValue.of("A plain room."));
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
  }

  /** What the player was told, ANSI codes stripped. */
  private List<String> type(String line) {
    ExecutionContext ctx = processor.typed(player, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(player.getDbRef())) {
        out.add(Ansi.strip(n.message()));
      }
    }
    return out;
  }

  @Test
  void aTransparentRoomSaysWhereEachExitLeads() throws IOException {
    start("");
    room.addFlag(Flag.TRANSPARENT);
    assertEquals(
        List.of(
            "Room",
            "A plain room.",
            "Contents:",
            "Widget(#5)",
            "Obvious exits:",
            "Out leads to Yard."),
        type("look"));
  }

  @Test
  void withQuietLookOffLookListsTheAttributes() throws IOException {
    start("quiet_look no\n");
    db.get(5).setAttribute(BuiltinAttributes.DESC, AttributeValue.of("Shiny."));
    db.get(5).setAttribute(BuiltinAttributes.SEX, AttributeValue.of("neuter"));
    assertEquals(List.of("Widget(#5)", "Shiny.", "Sex: neuter"), type("look Widget"));
  }

  @Test
  void fixedPlayersGetTheConfiguredMessages() throws IOException {
    start("fixed_home_message You are fixed.\nfixed_tel_message Not you.\n");
    player.addFlag(Flag.FIXED);
    assertEquals(List.of("You are fixed."), type("home"));
    assertEquals(List.of("Not you."), type("@teleport #2"));
    assertEquals(room.getDbRef(), player.getLocation());
  }

  @Test
  void withLookObeyTerseOffATersePlayerSeesNoDescription() throws IOException {
    start("look_obey_terse no\n");
    player.addFlag(Flag.TERSE);
    assertEquals(List.of("Room", "Contents:", "Widget(#5)", "Obvious exits:", "Out"), type("look"));
  }

  @Test
  void homeTakesThePlayerHomeAndExitsMove() throws IOException {
    start("");
    type("home");
    assertEquals(yard.getDbRef(), player.getLocation());
    Locations.move(db, player, room.getDbRef());
    assertEquals(List.of("Yard"), type("o"));
    assertEquals(yard.getDbRef(), player.getLocation());
  }
}
