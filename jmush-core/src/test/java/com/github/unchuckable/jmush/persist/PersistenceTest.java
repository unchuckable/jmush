package com.github.unchuckable.jmush.persist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link Persistence} over {@link SqliteStore} and {@link MemoryStore}. */
class PersistenceTest {

  @TempDir Path dir;

  private Database db;
  private CommandProcessor processor;
  private MushObject wizard;

  private void newGame() {
    db = new Database();
    Players.makeMinimal(db);
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    wizard = db.get(Database.GOD);
  }

  private void type(String... lines) {
    for (String line : lines) {
      processor.typed(wizard, line);
    }
  }

  /** The saved form of {@code database}, for comparing two databases. */
  private static Snapshot saved(Database database) {
    return new Snapshot(Snapshots.definitions(database), Snapshots.objects(database), List.of());
  }

  private static Database loaded(Store store) throws IOException {
    Database again = new Database();
    assertTrue(new Persistence(again, store).load());
    return again;
  }

  @Test
  void aDumpLoadsBackAsTheSameDatabaseFirstWholeThenChangesOnly() throws IOException {
    newGame();
    type(
        "@create Widget",
        "&counter widget=1",
        "@set widget/counter=visual",
        "@dig/teleport Hall=Out;o,Back;b",
        "@lock widget=me",
        "@desc here=A hall.",
        "@alias me=Wiz",
        "@daily widget=think good morning");
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(db, store);
    assertTrue(persistence.dump());
    assertTrue(Files.exists(store.file()));
    assertFalse(Files.exists(dir.resolve("jmush.db.prev")));
    assertFalse(Files.exists(dir.resolve("jmush.db.new")));
    assertEquals(saved(db), saved(loaded(store)));
    assertTrue(db.changedObjects().isEmpty());

    type("&counter widget=2", "@name widget=Gadget", "@create Gizmo", "&newattr me=x");
    BitSet changed = db.changedObjects();
    assertTrue(changed.cardinality() < db.top(), "only some objects changed: " + changed);
    assertTrue(persistence.dump());
    assertTrue(Files.exists(dir.resolve("jmush.db.prev")));
    Database again = loaded(store);
    assertEquals(saved(db), saved(again));
    // loading restores what isn't stored directly: the alias index; no @daily entries yet
    assertSame(again.get(Database.GOD), again.playerByName("wiz"));
    assertTrue(again.cron().entries().isEmpty());
    assertTrue(again.changedObjects().isEmpty());
    // the previous generation is the first dump
    Database previous = loaded(new SqliteStore(dir.resolve("jmush.db.prev")));
    assertEquals("Widget", previous.get(2).getName());
  }

  @Test
  void aFailedDumpKeepsItsChangesForTheNext() throws IOException {
    newGame();
    MemoryStore memory = new MemoryStore();
    boolean[] fail = {true};
    Store flaky =
        new Store() {
          @Override
          public java.util.Optional<Snapshot> load() {
            return memory.load();
          }

          @Override
          public void save(Changes changes) throws IOException {
            if (fail[0]) {
              throw new IOException("disk full");
            }
            memory.save(changes);
          }
        };
    Persistence persistence = new Persistence(db, flaky);
    type("@create Widget");
    BitSet before = db.changedObjects();
    assertFalse(persistence.dump());
    assertEquals(before, db.changedObjects());
    fail[0] = false;
    assertTrue(persistence.dump());
    assertEquals(saved(db), saved(loaded(memory)));
  }

  @Test
  void sectionsGoToTheirModulesAndUnclaimedOnesAreKept() throws IOException {
    newGame();
    MemoryStore store = new MemoryStore();
    Persistence first = new Persistence(db, store);
    List<List<String>> state = new ArrayList<>(List.of(List.of("a", "", "1:2"), List.of()));
    first.attach("notes", new Rows(state));
    first.attach("mail", new Rows(new ArrayList<>(List.of(List.of("hello")))));
    assertTrue(first.dump());

    // a game without the mail module keeps its section
    Database again = new Database();
    Persistence second = new Persistence(again, store);
    assertTrue(second.load());
    Rows notes = new Rows(new ArrayList<>());
    second.attach("notes", notes);
    assertEquals(state, notes.rows);
    assertTrue(second.dump());
    Section mail =
        store.last().sections().stream().filter(s -> s.name().equals("mail")).findFirst().get();
    assertEquals(List.of(List.of("hello")), mail.rows());
  }

  @Test
  void sectionRowsSurviveTheEncoding() {
    List<String> row = List.of("", ":", "12:ab", "x".repeat(300), "a\nb");
    assertEquals(row, SqliteStore.decodeRow(SqliteStore.encodeRow(row)));
    assertEquals(List.of(), SqliteStore.decodeRow(SqliteStore.encodeRow(List.of())));
    assertThrows(IllegalArgumentException.class, () -> SqliteStore.decodeRow("5:abc"));
  }

  @Test
  void aFileThatIsNoJmushDumpIsRefused() throws IOException {
    Path other = dir.resolve("other.db");
    Files.writeString(other, "not a database");
    assertThrows(IOException.class, () -> new SqliteStore(other).load());
    assertTrue(new SqliteStore(dir.resolve("missing.db")).load().isEmpty());
  }

  @Test
  void valuesOfDeletedAttributesAreLeftOut() throws IOException {
    newGame();
    type("&temp me=gone");
    db.attributes().delete("TEMP");
    MemoryStore store = new MemoryStore();
    assertTrue(new Persistence(db, store).dump());
    Database again = loaded(store);
    assertNotNull(again.get(DbRef.of(1)));
    assertTrue(
        again.get(DbRef.of(1)).getAttributes().keySet().stream()
            .noneMatch(a -> a.name().equals("TEMP")));
    assertEquals(
        db.get(1).getAttributes().get(BuiltinAttributes.LASTPAGE),
        again.get(1).getAttributes().get(BuiltinAttributes.LASTPAGE));
  }

  /** A section handler over a list of rows. */
  private static final class Rows implements SectionHandler {
    List<List<String>> rows;

    Rows(List<List<String>> rows) {
      this.rows = rows;
    }

    @Override
    public List<List<String>> save(Database db) {
      return rows;
    }

    @Override
    public void load(Database db, List<List<String>> rows) {
      this.rows = rows;
    }
  }
}
