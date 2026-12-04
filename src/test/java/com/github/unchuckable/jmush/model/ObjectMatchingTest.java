package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.TextMode;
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
    ObjectMatching md =
        ObjectMatching.init(Perspective.withoutLocks(db), db.get(DbRef.of(1)), "red", null);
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
    assertSame(
        db.get(DbRef.of(2)),
        ObjectMatching.match(Perspective.withoutLocks(db), db.get(DbRef.of(1)), "red"));
  }

  @Test
  void nameHelpers() {
    assertTrue(NameMatching.matchesExitFromList(TextRules.COMPATIBLE, "o", "Out;o; exit"));
    assertTrue(NameMatching.matchesExitFromList(TextRules.COMPATIBLE, "EXIT", "Out;o; exit"));
    assertFalse(NameMatching.matchesExitFromList(TextRules.COMPATIBLE, "ou", "Out;o; exit"));
    assertTrue(NameMatching.stringMatch(TextRules.COMPATIBLE, "JmushFixture_box", "bo"));
    assertFalse(NameMatching.stringMatch(TextRules.COMPATIBLE, "JmushFixture_box", ""));
    assertFalse(NameMatching.stringMatch(TextRules.COMPATIBLE, "old-coin", "-coin"));
    // compatible mode: only ASCII has case, and accented letters aren't word characters
    assertFalse(NameMatching.stringCompare(TextRules.COMPATIBLE, "Éclair", "éclair"));
    assertTrue(NameMatching.stringMatch(TextRules.COMPATIBLE, "Éclair", "cl"));
  }

  @Test
  void cLocaleLeavesNonAsciiAlone() {
    assertEquals("àÉ SS ß", CLocale.toUpper("àÉ ss ß"));
    assertEquals("àé ss", CLocale.toLower("àé SS"));
    assertSame("ABC", CLocale.toUpper("ABC"));
    char fileSeparator = (char) 28; // whitespace to Java, not to C's isspace
    assertFalse(CLocale.isSpace(fileSeparator));
    assertTrue(CLocale.isSpace((char) 11));
    assertFalse(CLocale.equalsIgnoreCase("É", "é"));
    assertEquals("x", CLocale.strip(" \tx\r\n"));
    assertEquals(fileSeparator + "x", CLocale.strip(fileSeparator + "x"));
  }

  @Test
  void textModeDirective() throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), "text_mode compatible\n");
    MushConfig compatible = ConfigLoader.load(dir.resolve("netmush.conf"));
    assertEquals(TextMode.COMPATIBLE, compatible.textMode());
    assertTrue(compatible.diagnostics().isEmpty());
    assertSame(TextRules.COMPATIBLE, new Database(compatible).text());

    Files.writeString(dir.resolve("netmush.conf"), "text_mode unicode\n");
    MushConfig unicode = ConfigLoader.load(dir.resolve("netmush.conf"));
    assertEquals(TextMode.COMPATIBLE, unicode.textMode());
    assertEquals(1, unicode.diagnostics().size());
    assertEquals(MushConfig.Diagnostic.Kind.INVALID_VALUE, unicode.diagnostics().get(0).kind());
  }
}
