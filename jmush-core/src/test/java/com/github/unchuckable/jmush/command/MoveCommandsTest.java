package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.TestGames;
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
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.file.Path;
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
    MushConfig config = TestGames.config(dir, conf);
    db = new Database(config);
    room = TestGames.object(0, "Room", ObjectType.ROOM, 1);
    MushObject god = TestGames.object(1, "God", ObjectType.PLAYER, 1);
    yard = TestGames.object(2, "Yard", ObjectType.ROOM, 1);
    player =
        TestGames.object(3, "Player", ObjectType.PLAYER, 3)
            .setLink(DbRef.of(2))
            .addFlag(Flag.CONNECTED);
    MushObject exit = TestGames.object(4, "Out;o", ObjectType.EXIT, 1).setLocation(yard.getDbRef());
    MushObject widget = TestGames.object(5, "Widget", ObjectType.THING, 3).setLink(DbRef.of(0));
    for (MushObject x : List.of(room, god, yard, player, exit, widget)) {
      db.add(x);
    }
    Locations.addExit(room, exit);
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    room.setAttribute(BuiltinAttributes.DESC, AttributeValue.of("A plain room."));
    processor = TestGames.processor(db);
  }

  /** What the player was told, ANSI codes stripped. */
  private List<String> type(String line) {
    ExecutionContext ctx = processor.typed(player, line);
    return TestGames.told(ctx, player).stream().map(Ansi::strip).toList();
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
