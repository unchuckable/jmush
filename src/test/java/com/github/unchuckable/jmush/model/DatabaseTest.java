package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The player-name index ({@code player_htab}) and {@link Database#add}'s bound. */
class DatabaseTest {

  private Database db;
  private MushObject alice;

  private static MushObject player(int dbref, String name) {
    DbRef ref = DbRef.of(dbref);
    return new MushObject().setDbRef(ref).setOwner(ref).setType(ObjectType.PLAYER).setName(name);
  }

  @BeforeEach
  void setUp() {
    db = new Database();
    alice = player(3, "Alice");
    db.add(alice);
  }

  private MushObject star(String name) {
    return ObjectMatching.match(Perspective.withoutLocks(db), alice, "*" + name);
  }

  @Test
  void findsPlayersByNameIgnoringCase() {
    assertSame(alice, db.playerByName("alice"));
    assertSame(alice, db.playerByName("ALICE"));
    assertSame(alice, star("aLiCe"));
    assertNull(db.playerByName("Bob"));
  }

  @Test
  void followsRenames() {
    alice.setName("Alicia");
    assertNull(db.playerByName("alice"));
    assertSame(alice, db.playerByName("alicia"));
    assertSame(alice, star("Alicia"));
  }

  @Test
  void followsTypeChanges() {
    MushObject thing = new MushObject().setDbRef(DbRef.of(4)).setName("Widget");
    db.add(thing);
    assertNull(db.playerByName("widget"), "things aren't in the player index");
    thing.setType(ObjectType.PLAYER);
    assertSame(thing, db.playerByName("widget"));
    thing.setType(ObjectType.THING);
    assertNull(db.playerByName("widget"));
  }

  @Test
  void objectsNamedBeforeBeingAddedAreIndexedOnAdd() {
    MushObject bob = player(5, "Bob");
    assertNull(db.playerByName("bob"));
    db.add(bob);
    assertSame(bob, db.playerByName("bob"));
  }

  @Test
  void aReplacedObjectLeavesTheIndex() {
    MushObject impostor = new MushObject().setDbRef(DbRef.of(3)).setName("Alice");
    db.add(impostor);
    assertNull(db.playerByName("alice"));
    alice.setName("Ghost"); // no longer in the database: no effect on the index
    assertNull(db.playerByName("ghost"));
  }

  @Test
  void sharedNamesGoToTheLowestDbrefAndPassOnWhenItLeaves() {
    MushObject second = player(7, "alice");
    db.add(second);
    assertSame(alice, db.playerByName("Alice"));
    alice.setName("Other");
    assertSame(second, db.playerByName("Alice"));
    assertSame(alice, db.playerByName("other"));
  }

  @Test
  void tracksConnectedPlayers() {
    assertTrue(db.connectedPlayers().isEmpty());
    alice.addFlag(Flag.CONNECTED);
    assertEquals(1, db.connectedPlayers().size());
    assertTrue(db.connectedPlayers().contains(alice));
    assertSame(alice, star("Ali"), "a unique prefix of a connected player");
    alice.setFlags(java.util.Set.of());
    assertTrue(db.connectedPlayers().isEmpty());
    assertNull(star("Ali"), "disconnected: exact names only");
  }

  @Test
  void connectedPrefixMustBeUniqueAndNotDark() {
    MushObject alfred = player(4, "Alfred").addFlag(Flag.CONNECTED);
    db.add(alfred);
    alice.addFlag(Flag.CONNECTED);
    assertNull(star("Al"), "two connected players start with Al");
    assertSame(alfred, star("Alf"));
    alfred.addFlag(Flag.DARK);
    assertNull(star("Alf"), "never a DARK one");
  }

  @Test
  void namesDefaultToEmptyAndMustNotBeNull() {
    assertEquals("", new MushObject().getName());
    assertThrows(NullPointerException.class, () -> new MushObject().setName(null));
  }

  @Test
  void addRejectsDbrefsOutOfRange() {
    assertThrows(
        IllegalArgumentException.class,
        () -> db.add(new MushObject().setDbRef(DbRef.of(2000000000))));
    assertThrows(IllegalArgumentException.class, () -> db.add(new MushObject()));
    assertFalse(db.top() > 4, "nothing was grown");
    db.add(new MushObject().setDbRef(DbRef.of(Database.MAX_DBREF)));
    assertEquals(Database.MAX_DBREF + 1, db.top());
  }
}
