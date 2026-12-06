package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@code @alias}'s entries in the player index, and the login record behind {@code @last}. */
class PlayerAliasTest {

  private static MushObject player(Database db, int number, String name) {
    MushObject p =
        new MushObject()
            .setDbRef(DbRef.of(number))
            .setName(name)
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(number));
    db.add(p);
    return p;
  }

  @Test
  void anAliasFindsItsPlayerUntilRemovedOrReplaced() {
    Database db = new Database();
    MushObject alice = player(db, 1, "Alice");
    MushObject bob = player(db, 2, "Bob");
    assertTrue(db.addPlayerAlias(alice, "Ally"));
    assertSame(alice, db.playerByName("ALLY"));
    // names and other players' aliases are taken; one's own name isn't an error, and isn't filed
    assertFalse(db.addPlayerAlias(bob, "ally"));
    assertFalse(db.addPlayerAlias(bob, "Alice"));
    assertTrue(db.addPlayerAlias(alice, "Alice"));
    assertSame(alice, db.playerByName("ally"));
    // a new alias replaces the old one; removing someone else's does nothing
    assertTrue(db.addPlayerAlias(alice, "Al"));
    assertNull(db.playerByName("ally"));
    db.removePlayerAlias(bob, "Al");
    assertSame(alice, db.playerByName("al"));
    db.removePlayerAlias(alice, "AL");
    assertNull(db.playerByName("al"));
  }

  @Test
  void anObjectThatStopsBeingAPlayerLosesItsAlias() {
    Database db = new Database();
    MushObject alice = player(db, 1, "Alice");
    db.addPlayerAlias(alice, "Ally");
    alice.setType(ObjectType.GARBAGE);
    assertNull(db.playerByName("Ally"));
  }

  @Test
  void loginRecordsKeepTheLastFourSuccessesAndThreeFailures() {
    LoginData record = LoginData.decode("");
    assertEquals(0, record.totalGood());
    for (int i = 1; i <= 5; i++) {
      record.recordGood("host" + i, "time" + i);
    }
    record.recordBad("bad1", "t1");
    record.recordBad("bad2", "t2");
    String encoded = record.encode();
    assertEquals(
        "#5;host5;time5;host4;time4;host3;time3;host2;time2;2;2;bad2;t2;bad1;t1;;;", encoded);
    LoginData again = LoginData.decode(encoded);
    assertEquals(encoded, again.encode());
    assertEquals(2, again.newBad());
    assertFalse(again.bad(2).isSet());
    again.recordGood("host6", "time6");
    assertEquals(0, again.newBad());
    assertEquals(new LoginData.Entry("host6", "time6"), again.good(0));
  }
}
