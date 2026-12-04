package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link SetCommands}: what the oracle corpus ({@code commands-setting.json}) doesn't show -- the
 * generated attribute commands' table and messages to a listener's container.
 */
class SetCommandsTest {

  private Database db;
  private MushObject player;
  private MushObject box;
  private CommandProcessor processor;

  @BeforeEach
  void setUp() {
    db = new Database();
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
            .setOwner(DbRef.of(2));
    box = new MushObject().setDbRef(DbRef.of(3)).setName("Box").setOwner(DbRef.of(2));
    db.add(room);
    db.add(god);
    db.add(player);
    db.add(box);
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, box, player.getDbRef());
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
  void everyCommandableBuiltinAttributeHasAnAtCommand() {
    List<String> names = SetCommands.attributeCommands().stream().map(CommandEntry::name).toList();
    assertTrue(names.contains("@desc"));
    assertTrue(names.contains("@va"));
    assertTrue(names.contains("@listen"));
    // AF_NOCMD ones have none
    assertFalse(names.contains("@lock"));
  }

  @Test
  void wizardOnlyAttributesNeedAWizardToBeSetByCommand() {
    type("@queuemax me=5");
    assertEquals(null, player.getAttribute(BuiltinAttributes.QUEUEMAX));
  }

  @Test
  void aCarriedThingThatStartsListeningTellsItsHolder() {
    assertEquals(List.of("Box is now listening.", "Set."), type("@listen box=*"));
    assertEquals(List.of("Box is no longer listening.", "Set."), type("@listen box="));
  }

  @Test
  void aPluralListenerAre() {
    type("@sex box=plural");
    assertEquals(List.of("Box are now listening.", "Set."), type("@set box=PUPPET"));
  }
}
