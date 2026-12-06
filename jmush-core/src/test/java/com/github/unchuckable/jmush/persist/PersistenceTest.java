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

  private static final Table NOTE =
      Table.of(
          "note", Column.text("text"), Column.integer("count"), Column.text("order").optional());

  private static final Table EMPTY = Table.of("empty", Column.integer("x"));

  @Test
  void sectionsGoToTheirModulesAndUnclaimedOnesAreKept() throws IOException {
    newGame();
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence first = new Persistence(db, store);
    List<TableRows> notes =
        List.of(
            new TableRows(
                NOTE,
                List.of(
                    NOTE.row("a", 1, null),
                    NOTE.row("", Long.MIN_VALUE, ""),
                    NOTE.row("x".repeat(9000), -5, "it's \"quoted\""))),
            new TableRows(EMPTY, List.of()));
    Tables noteHandler = new Tables(notes);
    first.attach("notes", noteHandler);
    first.attach("mail", new Tables(List.of(new TableRows(EMPTY, List.of(EMPTY.row(7))))));
    assertTrue(first.dump());

    // a game without the mail module keeps its section, through a dump of its own
    Database again = new Database();
    Persistence second = new Persistence(again, store);
    assertTrue(second.load());
    Tables loaded = new Tables(List.of());
    second.attach("notes", loaded);
    assertEquals(notes, loaded.saved.tables());
    assertEquals(null, loaded.saved.rows("note").get(0).text("order"));
    assertEquals(List.of(), loaded.saved.rows("nosuch"));
    assertTrue(second.dump());
    Section mail = new Persistence(new Database(), store).loadedSection("mail");
    assertEquals(List.of(EMPTY.row(7)), mail.rows("empty"));
  }

  @Test
  void rowsAndNamesAreChecked() {
    assertThrows(IllegalArgumentException.class, () -> NOTE.row("a", 1));
    assertThrows(IllegalArgumentException.class, () -> NOTE.row(null, 1, null));
    assertThrows(IllegalArgumentException.class, () -> NOTE.row("a", "1", null));
    assertThrows(IllegalArgumentException.class, () -> Table.of("Bad", Column.text("x")));
    assertThrows(IllegalArgumentException.class, () -> Column.text("x y"));
    assertThrows(
        IllegalArgumentException.class, () -> Table.of("t", Column.text("x"), Column.text("x")));
    assertThrows(IllegalArgumentException.class, () -> Section.checkName("attribute"));
    assertThrows(IllegalArgumentException.class, () -> Section.checkName("my_module"));
    assertThrows(IllegalArgumentException.class, () -> NOTE.row("a", 1, null).integer("text"));
    assertThrows(IllegalArgumentException.class, () -> NOTE.row("a", 1, null).text("nosuch"));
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

  /** A section handler over fixed tables, remembering what it loaded. */
  private static final class Tables implements SectionHandler {
    final List<TableRows> tables;
    Section saved;

    Tables(List<TableRows> tables) {
      this.tables = tables;
    }

    @Override
    public List<TableRows> save(Database db) {
      return tables;
    }

    @Override
    public void load(Database db, Section saved) {
      this.saved = saved;
    }
  }
}
