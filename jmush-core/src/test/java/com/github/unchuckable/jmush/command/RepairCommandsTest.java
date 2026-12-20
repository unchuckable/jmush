package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @fixdb}, {@code @freelist} and {@code @logrotate}: God-only repair tools the oracle corpus
 * can't exercise without damaging its database.
 */
class RepairCommandsTest {

  private Database db;
  private CommandProcessor processor;
  private MushObject god;

  @BeforeEach
  void setUp() {
    db = new Database();
    Players.makeMinimal(db);
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    god = db.get(Database.GOD);
  }

  private List<String> typed(MushObject player, String line) {
    ExecutionContext ctx = processor.typed(player, line);
    return ctx.command().notifications().stream().map(n -> n.message()).toList();
  }

  private MushObject create(String name) {
    typed(god, "@create " + name);
    return db.get(db.top() - 1);
  }

  @Test
  void fixdbSetsFieldsWithoutListSurgery() {
    MushObject box = create("Box");
    MushObject bag = create("Bag");
    assertEquals(List.of("Location set to #0"), typed(god, "@fixdb/location box=here"));
    assertEquals(DbRef.of(0), box.getLocation());
    // God's inventory still lists it: @fixdb sets the field only
    assertEquals(bag.getDbRef(), god.getContents());
    assertEquals(List.of("Owner set to " + bag.getDbRef()), typed(god, "@fixdb/owner box=bag"));
    assertEquals(bag.getDbRef(), box.getOwner());
    assertEquals(List.of("Pennies set to 42"), typed(god, "@fixdb/pennies box=42"));
    assertEquals(42, box.getPennies());
    assertEquals(List.of("Next set to #1"), typed(god, "@fixdb/next box=me"));
    assertEquals(DbRef.of(1), box.getNext());
  }

  @Test
  void fixdbSetsNothingAfterAFailedValueMatch() {
    MushObject box = create("Box");
    assertEquals(
        List.of("I don't see that here.", "Contents set to #-1"),
        typed(god, "@fixdb/contents box=nowhere"));
    assertEquals(DbRef.NOTHING, box.getContents());
  }

  @Test
  void fixdbWithoutASwitchDoesNothing() {
    create("Box");
    assertEquals(List.of(), typed(god, "@fixdb box=me"));
    assertEquals(List.of("I don't see that here."), typed(god, "@fixdb/owner nothing=me"));
  }

  @Test
  void fixdbRenamesByPlayerNameRules() {
    MushObject box = create("Box");
    assertEquals(
        List.of("Warning: That is not a reasonable name.", "Name set to me"),
        typed(god, "@fixdb/rename box=me"));
    assertEquals("me", box.getName());
    MushObject bob = Players.create(db, "Bob", "secret", false, message -> {});
    assertEquals(List.of("That name is already in use."), typed(god, "@fixdb/rename *bob=Wizard"));
    // even its own name, as in C
    assertEquals(List.of("That name is already in use."), typed(god, "@fixdb/rename *bob=Bob"));
    assertEquals(List.of("Name set to Robert"), typed(god, "@fixdb/rename *bob=Robert"));
    assertEquals(bob, db.playerByName("Robert"));
    god.addFlag(Flag.QUIET);
    assertEquals(List.of(), typed(god, "@fixdb/rename *robert=Bobby"));
    assertEquals("Bobby", bob.getName());
  }

  @Test
  void fixdbIsGodsOnly() {
    MushObject wizard = Players.create(db, "Merlin", "secret", false, message -> {});
    wizard.addFlag(Flag.WIZARD);
    assertEquals(List.of("Permission denied."), typed(wizard, "@fixdb/pennies me=5"));
  }

  @Test
  void freelistMovesCleanGarbageToTheHead() {
    MushObject a = create("A");
    MushObject b = create("B");
    MushObject c = create("C");
    for (MushObject x : List.of(a, b, c)) {
      typed(god, "@destroy/instant " + x.getDbRef());
    }
    db.makeFreelist();
    assertEquals(a.getDbRef(), db.freelistHead());
    assertEquals(
        List.of("Object placed at the head of the freelist."),
        typed(god, "@freelist " + c.getDbRef()));
    assertEquals(c.getDbRef(), db.freelistHead());
    // c's predecessor (b) now links past it; c leads to the old head
    assertEquals(DbRef.NOTHING, b.getLink());
    assertEquals(a.getDbRef(), c.getLink());
    assertEquals(
        List.of("That object is already at the head of the freelist."),
        typed(god, "@freelist " + c.getDbRef()));
    assertEquals(c.getDbRef(), db.newObjectRef());
  }

  @Test
  void freelistRefusals() {
    MushObject box = create("Box");
    assertEquals(List.of("I don't see that here."), typed(god, "@freelist box"));
    assertEquals(List.of("I don't see that here."), typed(god, "@freelist #"));
    assertEquals(List.of("I don't see that here."), typed(god, "@freelist #9999"));
    assertEquals(
        List.of("That object is not clean garbage."), typed(god, "@freelist " + box.getDbRef()));
    assertEquals(ObjectType.THING, box.getType());
  }

  @Test
  void logrotateAnswers() {
    assertEquals(List.of("Logs rotated."), typed(god, "@logrotate"));
  }
}
