package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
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
 * {@link BuildCommands}: what the oracle corpus ({@code commands-building.json}) can't show --
 * configuration the oracle doesn't use and zones on new objects.
 */
class BuildCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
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
    MushObject zone = new MushObject().setDbRef(DbRef.of(2)).setName("Zone").setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(3))
            .setZone(zone.getDbRef())
            .setPennies(100);
    db.add(room);
    db.add(god);
    db.add(zone);
    db.add(player);
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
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
  void newObjectsTakeTheCreatorsZoneUnlessAutozoneIsOff() throws IOException {
    start("");
    type("@create Widget");
    assertEquals(DbRef.of(2), db.get(4).getZone());
    start("autozone no\n");
    type("@create Widget");
    assertEquals(DbRef.NOTHING, db.get(4).getZone());
  }

  @Test
  void theBuildingLimitStopsCreation() throws IOException {
    start("building_limit 5\n");
    assertEquals(List.of("The database building limit has been reached."), type("@create Widget"));
    assertEquals(100, player.getPennies());
  }

  @Test
  void costsAndValuesFollowTheConfiguredMoney() throws IOException {
    start("create_min_cost 20\nsacrifice_factor 2\nsacrifice_adjust 0\nmoney_name_plural coins\n");
    type("@create Widget");
    assertEquals(80, player.getPennies());
    assertEquals(10, db.get(4).getPennies());
    assertEquals(List.of("Sorry, you don't have enough coins."), type("@create Gadget=505"));
  }
}
