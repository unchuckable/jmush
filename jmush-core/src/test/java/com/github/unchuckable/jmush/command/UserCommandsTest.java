package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link UserCommands} and {@code CommandPatterns}' index: what the oracle corpus ({@code
 * commands-user.json}) can't show -- the master room, configuration, attribute-table changes.
 */
class UserCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
  private MushObject widget;
  private CommandProcessor processor;
  private QueueRunner queue;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_000), ZoneOffset.UTC));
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
    widget = new MushObject().setDbRef(DbRef.of(3)).setName("Widget").setOwner(DbRef.of(2));
    for (MushObject x : List.of(room, god, player, widget)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    MushObject master =
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setName("Master")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(2))
            .addFlag(Flag.COMMANDS);
    MushObject global =
        new MushObject()
            .setDbRef(DbRef.of(5))
            .setName("Global")
            .setOwner(DbRef.of(2))
            .addFlag(Flag.COMMANDS);
    db.add(master);
    db.add(global);
    Locations.move(db, global, master.getDbRef());
    widget.addFlag(Flag.COMMANDS);
    set(widget, "DYN", "$dyn:@pemit %#=dyn");
    set(widget, "BOTH", "$both:@pemit %#=local both");
    set(global, "GL", "$global *:@pemit %#=global %0");
    set(global, "BOTH", "$both:@pemit %#=global both");
    set(master, "MR", "$mroom:@pemit %#=master room");
    set(player, "OWN", "$own:@pemit %#=own");
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    queue = new QueueRunner(processor);
  }

  private void set(MushObject thing, String name, String text) {
    db.attributes()
        .getOrCreate(name)
        .ifPresent(a -> thing.setAttribute(a, AttributeValue.of(text)));
  }

  /** What the player was told by {@code line} and the queue runs after it. */
  private List<String> type(String line) {
    List<ExecutionContext> ran = new ArrayList<>();
    ran.add(processor.typed(player, line));
    queue.runTop(100, ran);
    return told(ran);
  }

  private List<String> told(List<ExecutionContext> contexts) {
    List<String> out = new ArrayList<>();
    for (ExecutionContext ctx : contexts) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(player.getDbRef())) {
          out.add(n.message());
        }
      }
    }
    return out;
  }

  @Test
  void theMasterRoomIsSearchedOnlyWhenNothingElseMatched() throws IOException {
    start("master_room 4\npemit_any_object 1\n");
    assertEquals(List.of("global x"), type("global x"));
    assertEquals(List.of("master room"), type("mroom"));
    assertEquals(List.of("local both"), type("both"));
  }

  @Test
  void withoutAMasterRoomGlobalCommandsAreUnknown() throws IOException {
    start("pemit_any_object 1\n");
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), type("global x"));
  }

  @Test
  void ownCommandsNeedBothSwitchesForAPlayer() throws IOException {
    start("player_match_own_commands 1\n");
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), type("own"));
    start("match_own_commands 1\nplayer_match_own_commands 1\n");
    player.addFlag(Flag.COMMANDS);
    assertEquals(List.of("own"), type("own"));
  }

  @Test
  void requireCmdsFlagOffSearchesEveryObject() throws IOException {
    start("require_cmds_flag 0\n");
    widget.removeFlag(Flag.COMMANDS);
    assertEquals(List.of("dyn"), type("dyn"));
  }

  @Test
  void aDeletedAttributeNameNoLongerMatchesEvenWhenIndexed() throws IOException {
    start("");
    assertEquals(List.of("dyn"), type("dyn"));
    assertTrue(db.attributes().delete("DYN"));
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), type("dyn"));
  }

  @Test
  void aRenamedAttributeKeepsMatching() throws IOException {
    start("");
    assertEquals(List.of("dyn"), type("dyn"));
    assertTrue(db.attributes().rename("DYN", "DYN2"));
    assertEquals(List.of("dyn"), type("dyn"));
  }

  @Test
  void onlyPatternWritesDropTheIndex() throws IOException {
    start("");
    assertEquals(List.of("dyn"), type("dyn"));
    Object index = widget.patternCache();
    set(widget, "COUNTER", "1");
    set(widget, "COUNTER", "2");
    assertSame(index, widget.patternCache());
    set(widget, "COUNTER", "$count:@pemit %#=counted");
    assertNull(widget.patternCache());
    assertEquals(List.of("counted"), type("count"));
    index = widget.patternCache();
    set(widget, "COUNTER", "3");
    assertNull(widget.patternCache());
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), type("count"));
    assertEquals(List.of("dyn"), type("dyn"));
  }
}
