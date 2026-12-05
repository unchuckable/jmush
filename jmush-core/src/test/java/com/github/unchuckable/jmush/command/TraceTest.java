package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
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
 * TRACE ({@code expressions.TraceExpression}): what the oracle corpus ({@code commands-trace.json},
 * recorded with the oracle's {@code trace_topdown}) can't show -- bottom-up order and {@code
 * trace_output_limit}.
 */
class TraceTest {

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
    player.addFlag(Flag.CONNECTED).addFlag(Flag.TRACE);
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
  void topDownShowsTheOutermostScanFirst() throws IOException {
    start("");
    assertEquals(
        List.of(
            "Player(#2)} '[add(1,[mul(2,3)])]' -> '7'",
            "Player(#2)} 'add(1,[mul(2,3)])' -> '7'",
            "Player(#2)} '[mul(2,3)]' -> '6'",
            "Player(#2)} 'mul(2,3)' -> '6'",
            "7"),
        type("think [add(1,[mul(2,3)])]"));
  }

  @Test
  void bottomUpShowsEachScanAsItEnds() throws IOException {
    start("trace_topdown 0\n");
    assertEquals(
        List.of(
            "Player(#2)} 'mul(2,3)' -> '6'",
            "Player(#2)} '[mul(2,3)]' -> '6'",
            "Player(#2)} 'add(1,[mul(2,3)])' -> '7'",
            "Player(#2)} '[add(1,[mul(2,3)])]' -> '7'",
            "7"),
        type("think [add(1,[mul(2,3)])]"));
  }

  @Test
  void pastTheLimitLinesAreDroppedAndCounted() throws IOException {
    start("trace_output_limit 2\n");
    assertEquals(
        List.of(
            "Player(#2)} '[mul(2,3)]' -> '6'",
            "Player(#2)} 'mul(2,3)' -> '6'",
            "2 lines of trace output discarded.",
            "7"),
        type("think [add(1,[mul(2,3)])]"));
  }

  @Test
  void untracedExecutorsShowNothing() throws IOException {
    start("");
    type("think 1");
    player.removeFlag(Flag.TRACE);
    ExecutionContext ctx = processor.typed(player, "think [add(1,[mul(2,3)])]");
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      out.add(n.message());
    }
    assertEquals(List.of("7"), out);
  }
}
