package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the oracle corpus ({@code world-matching.json}) can't show: it runs with {@code
 * no_ambiguous_match} off. The matching rules themselves are oracle-verified there.
 */
class ObjectMatchingTest {

  @TempDir Path dir;

  private Database world(MushConfig config) {
    Database db = new Database(config);
    MushObject room = new MushObject().setDbRef(DbRef.of(0)).setName("Room");
    room.setType(ObjectType.ROOM);
    MushObject player =
        new MushObject().setDbRef(DbRef.of(1)).setName("Me").setType(ObjectType.PLAYER);
    MushObject first = new MushObject().setDbRef(DbRef.of(2)).setName("red ball");
    MushObject second = new MushObject().setDbRef(DbRef.of(3)).setName("red box");
    db.add(room).add(player).add(first).add(second);
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, first, room.getDbRef());
    Locations.move(db, second, room.getDbRef()); // newest first: red box, red ball, Me
    return db;
  }

  @Test
  void ambiguousMatchFailsByDefault() {
    Database db = world(MushConfig.defaults());
    ObjectMatching md = ObjectMatching.init(db, db.get(DbRef.of(1)), "red", null);
    md.matchEverything(ObjectMatching.EXIT_PARENTS);
    assertNull(md.result());
    assertTrue(md.isAmbiguous());
  }

  @Test
  void noAmbiguousMatchTakesTheLastCandidate() throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), "no_ambiguous_match yes\n");
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    assertTrue(config.noAmbiguousMatch());
    Database db = world(config);
    // the contents list is walked newest first, so red ball is offered last
    assertSame(db.get(DbRef.of(2)), ObjectMatching.match(db, db.get(DbRef.of(1)), "red"));
  }

  @Test
  void nameHelpers() {
    assertTrue(NameMatching.matchesExitFromList("o", "Out;o; exit"));
    assertTrue(NameMatching.matchesExitFromList("EXIT", "Out;o; exit"));
    assertFalse(NameMatching.matchesExitFromList("ou", "Out;o; exit"));
    assertTrue(NameMatching.stringMatch("JmushFixture_box", "bo"));
    assertFalse(NameMatching.stringMatch("JmushFixture_box", ""));
    assertFalse(NameMatching.stringMatch("old-coin", "-coin"));
  }
}
