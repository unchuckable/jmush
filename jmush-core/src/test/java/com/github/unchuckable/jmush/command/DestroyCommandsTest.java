package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link DestroyCommands} and {@link Destruction}: what the oracle corpus ({@code
 * commands-destroy.json}) can't show -- the free list (the oracle's holds garbage from earlier
 * files) and destroying players (its world players persist).
 */
class DestroyCommandsTest {

  private Database db;
  private Game game;
  private MushObject god;

  @BeforeEach
  void setUp() {
    db = new Database();
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
  }

  /** What {@code to} was told while {@code who} typed {@code line}. */
  private List<String> type(MushObject who, String line, MushObject to) {
    ExecutionContext ctx = game.processor().typed(who, line);
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(to.getDbRef())) {
        lines.add(n.message());
      }
    }
    return lines;
  }

  private DbRef create(String name) {
    type(god, "@create " + name, god);
    return db.get(db.top() - 1).getName().equals(name) ? DbRef.of(db.top() - 1) : findThing(name);
  }

  private DbRef findThing(String name) {
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && x.getType() == ObjectType.THING && x.getName().equals(name)) {
        return x.getDbRef();
      }
    }
    throw new AssertionError("no thing " + name);
  }

  @Test
  void dbckRecyclesGarbageLowestFirst() {
    DbRef a = create("A");
    DbRef b = create("B");
    type(god, "@destroy/instant " + b, god);
    type(god, "@destroy/instant " + a, god);
    assertEquals(ObjectType.GARBAGE, db.get(a).getType());
    assertTrue(Database.isClean(db.get(a)));
    // the free list is only rebuilt by @dbck
    DbRef c = create("C");
    assertEquals(DbRef.of(b.number() + 1), c);
    assertEquals(List.of("Done."), type(god, "@dbck", god));
    assertEquals(a, create("D"));
    assertEquals(b, create("E"));
    assertEquals(DbRef.of(c.number() + 1), create("F"));
    assertEquals("D", db.get(a).getName());
  }

  @Test
  void aDestroyedPlayersPossessionsGoToTheDestroyer() {
    MushObject bob = Players.create(db, "Bob", "secret", false, m -> {});
    Locations.move(db, bob, Players.startRoom(db));
    bob.setPennies(100);
    type(bob, "@create Hat", bob);
    MushObject hat = db.get(findThing("Hat"));
    assertEquals(bob.getDbRef(), hat.getOwner());
    String ref = bob.getName() + "(#" + bob.getDbRef().number() + ")";
    assertEquals(
        List.of("Sorry, that object is protected.  Use @destroy/override to destroy it."),
        type(god, "@destroy *Bob", god));
    assertEquals(
        List.of("The player shakes and begins to crumble.", "Destroyed. Bob's " + ref),
        type(god, "@destroy/override *Bob", god));
    assertTrue(bob.hasFlag(Flag.GOING));
    assertEquals(
        "1",
        bob.getAttribute(com.github.unchuckable.jmush.model.BuiltinAttributes.DESTROYER).text());
    assertEquals(List.of("(1 objects @chowned to you)", "Done."), type(god, "@dbck", god));
    assertEquals(ObjectType.GARBAGE, bob.getType());
    assertNull(db.playerByName("Bob"));
    assertEquals(god.getDbRef(), hat.getOwner());
    assertTrue(hat.hasFlag(Flag.HALTED));
    // check_contents_chains sent what Bob carried home before he was purged
    assertEquals(Locations.home(hat), hat.getLocation());
    assertEquals(Players.startRoom(db), hat.getLocation());
  }

  @Test
  void aGoingThingsContentsGoHomeAtTheNextDbck() {
    DbRef box = create("Box");
    DbRef ball = create("Ball");
    Locations.move(db, db.get(ball), box);
    assertEquals(box, db.get(ball).getLocation());
    type(god, "@destroy " + box, god);
    assertTrue(db.get(box).hasFlag(Flag.GOING));
    type(god, "@dbck", god);
    assertEquals(ObjectType.GARBAGE, db.get(box).getType());
    assertEquals(Locations.home(db.get(ball)), db.get(ball).getLocation());
  }

  /**
   * A contents list that leads back into itself, which C's {@code check_loc_contents} never ends.
   */
  @Test
  void dbckCutsAContentsListThatIsARing() {
    DbRef first = create("First");
    DbRef second = create("Second");
    assertEquals(second, god.getContents());
    db.get(first).setNext(second);
    assertEquals(List.of("Done."), type(god, "@dbck", god));
    assertEquals(second, god.getContents());
    assertEquals(first, db.get(second).getNext());
    assertEquals(DbRef.NOTHING, db.get(first).getNext());
    assertEquals(god.getDbRef(), db.get(first).getLocation());
  }
}
