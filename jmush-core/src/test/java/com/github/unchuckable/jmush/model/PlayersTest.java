package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link Players} and {@link ObjectNames}: creating players, passwords, the minimal database. */
class PlayersTest {

  @Test
  void theMinimalDatabaseIsLimboAndWizard() {
    Database db = new Database();
    Players.makeMinimal(db);
    MushObject limbo = db.get(0);
    MushObject god = db.get(1);
    assertEquals("Limbo", limbo.getName());
    assertEquals(ObjectType.ROOM, limbo.getType());
    assertEquals(Database.GOD, limbo.getOwner());
    assertEquals("Wizard", god.getName());
    assertTrue(god.hasFlag(Flag.WIZARD));
    assertEquals(limbo.getDbRef(), god.getLocation());
    assertEquals(god.getDbRef(), limbo.getContents());
    assertEquals(limbo.getDbRef(), god.getLink());
    assertTrue(Players.checkPassword(god, "potrzebie"));
    assertFalse(Players.checkPassword(god, "wrong"));
    // stored crypt()ed, and the stored form itself doesn't work as a password
    String stored = god.getAttribute(BuiltinAttributes.PASS).text();
    assertEquals(13, stored.length());
    assertTrue(stored.startsWith("XX"));
    assertFalse(Players.checkPassword(god, stored));
  }

  @Test
  void createChecksPasswordNameAndUniqueness() {
    Database db = new Database();
    Players.makeMinimal(db);
    List<String> complaints = new ArrayList<>();
    MushObject joe = Players.create(db, "  Joe   Bloggs ", "  secret ", false, complaints::add);
    assertEquals("Joe Bloggs", joe.getName());
    assertEquals(DbRef.of(2), joe.getDbRef());
    assertSame(joe, db.playerByName("joe bloggs"));
    assertEquals(joe.getDbRef(), joe.getOwner());
    assertEquals(DbRef.of(0), joe.getLink());
    assertTrue(Players.checkPassword(joe, "secret"));
    assertEquals("20 20 20 20 20", joe.getAttribute(BuiltinAttributes.QUOTA).text());
    assertNull(Players.create(db, "Joe Bloggs", "x", false, complaints::add));
    assertNull(Players.create(db, "Bad=Name", "x", false, complaints::add));
    assertNull(Players.create(db, "Fine", "", false, complaints::add));
    assertEquals(
        List.of(
            "The name Joe Bloggs is already taken.",
            "That's a silly name for a player!",
            "Null passwords are not allowed."),
        complaints);
  }

  @Test
  void playerNameRules() {
    TextRules text = TextRules.COMPATIBLE;
    assertTrue(ObjectNames.okPlayerName(text, "Jo_e-1.'s", true));
    assertTrue(ObjectNames.okPlayerName(text, "Two Words", true));
    assertFalse(ObjectNames.okPlayerName(text, "Two Words", false));
    assertFalse(ObjectNames.okPlayerName(text, "me", true));
    assertFalse(ObjectNames.okPlayerName(text, "*star", true));
    assertFalse(ObjectNames.okPlayerName(text, "semi;colon", true));
    assertFalse(ObjectNames.okPlayerName(text, "TwentyTwoCharactersAbc", true));
    assertTrue(ObjectNames.okPlayerName(text, "TwentyOneCharactersAb", true));
  }

  @Test
  void passwordRules() {
    assertNull(ObjectNames.passwordProblem("secret", false));
    assertNull(ObjectNames.passwordProblem("Secret1", true));
    assertNull(ObjectNames.passwordProblem("Secret!", true));
    assertEquals("Illegal character in password.", ObjectNames.passwordProblem("two words", false));
    assertEquals(
        "Please choose another password.", ObjectNames.passwordProblem("XXabcdefghijk", false));
  }
}
