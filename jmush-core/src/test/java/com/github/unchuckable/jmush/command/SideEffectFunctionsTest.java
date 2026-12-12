package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.ControlFlag;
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
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The side-effect functions' permission check ({@code check_command}): what the corpus ({@code
 * functions-side-effects.json}) can't switch on the oracle -- the building and interpret switches,
 * changed command permissions, an {@code @addcommand} over a checked name.
 */
class SideEffectFunctionsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject god;
  private MushObject player;
  private CommandProcessor processor;

  private void start() throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, "");
    db = new Database(ConfigLoader.load(file));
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
            .setOwner(DbRef.of(1))
            .addFlag(Flag.WIZARD);
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .setPennies(1000);
    for (MushObject x : List.of(room, god, player)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
  }

  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = processor.typed(who, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(who.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  @Test
  void buildingSwitchedOffRefusesBuildingFunctionsToNonBuilders() throws IOException {
    start();
    db.setEnabled(ControlFlag.BUILDING, false);
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(player, "think create(Gizmo,10)"));
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(player, "think set(me,FOO:bar)"));
    assertEquals(List.of("Permission denied."), type(player, "think command(@name,me,X)"));
    player.addPower(com.github.unchuckable.jmush.model.Power.BUILDER);
    assertEquals(List.of("Set."), type(player, "think set(me,FOO:bar)"));
  }

  @Test
  void theInterpretSwitchIsNotChecked() throws IOException {
    start();
    db.setEnabled(ControlFlag.INTERPRET, false);
    assertEquals(List.of("hi"), type(player, "think pemit(me,hi)"));
  }

  @Test
  void theCommandsCurrentPermissionsDecide() throws IOException {
    start();
    processor.table().access("@pemit wizard", message -> {});
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(player, "think pemit(me,hi)"));
    assertEquals(List.of("hi"), type(god, "think pemit(me,hi)"));
    db.attributes()
        .getOrCreate("CMD")
        .ifPresent(
            a ->
                god.setAttribute(
                    a, com.github.unchuckable.jmush.model.AttributeValue.of("$@pemit *:think x")));
    type(god, "@addcommand @pemit=me/CMD");
    // the added command has no permissions; the built-in body still runs
    assertEquals(List.of("hi"), type(player, "think pemit(me,hi)"));
  }
}
