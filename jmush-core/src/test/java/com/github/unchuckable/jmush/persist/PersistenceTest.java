package com.github.unchuckable.jmush.persist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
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
    processor = TestGames.processor(db);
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
          public Optional<Snapshot> load() {
            return memory.load();
          }

          @Override
          public boolean exists() {
            return memory.exists();
          }

          @Override
          public void save(Snapshot all) throws IOException {
            check();
            memory.save(all);
          }

          @Override
          public void update(Changes changes) throws IOException {
            check();
            memory.update(changes);
          }

          private void check() throws IOException {
            if (fail[0]) {
              throw new IOException("disk full");
            }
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
    // the same for one that changes the last, with a deleted attribute
    type("&temp widget=1");
    assertTrue(persistence.dump());
    type("@attribute/delete temp", "@name me=Mage");
    fail[0] = true;
    assertFalse(persistence.dump());
    fail[0] = false;
    assertTrue(persistence.dump());
    assertEquals(saved(db), saved(loaded(memory)));
  }

  /** A store whose dumps wait until the test lets them go on. */
  private static final class SlowStore implements Store {
    final MemoryStore memory = new MemoryStore();
    final Semaphore permits = new Semaphore(0);

    @Override
    public Optional<Snapshot> load() {
      return memory.load();
    }

    @Override
    public boolean exists() {
      return memory.exists();
    }

    @Override
    public void save(Snapshot all) {
      permits.acquireUninterruptibly();
      memory.save(all);
    }

    @Override
    public void update(Changes changes) {
      permits.acquireUninterruptibly();
      memory.update(changes);
    }
  }

  @Test
  void aStartedDumpIsTheDatabaseAsItWasThen() throws IOException {
    newGame();
    SlowStore store = new SlowStore();
    Persistence persistence = new Persistence(db, store);
    db.setDumps(persistence);
    type("@create Widget");
    for (String name : List.of("first", "second")) { // a whole dump, then one of changes
      type("&note widget=" + name);
      Snapshot then = saved(db);
      persistence.start();
      assertTrue(persistence.running());
      type("&note widget=later", "@create Gizmo", "&other me=x");
      assertEquals(
          List.of("Dumping. Please try again later."),
          processor.typed(wizard, "@dump").command().notifications().stream()
              .map(n -> n.message())
              .toList());
      store.permits.release();
      assertTrue(persistence.await());
      assertFalse(persistence.running());
      assertEquals(then, saved(loaded(store)));
    }
    // what came while it was written is the next one's
    store.permits.release();
    assertTrue(persistence.dump());
    assertEquals(saved(db), saved(loaded(store)));
  }

  @Test
  void aDumpWithoutChangesWritesNothingUnlessTheFileIsGone() throws IOException {
    newGame();
    MemoryStore memory = new MemoryStore();
    Persistence persistence = new Persistence(db, memory);
    Tables tables = new Tables(List.of(new TableRows(EMPTY, List.of(EMPTY.row(7)))));
    persistence.attach("mail", tables);
    assertTrue(persistence.dump());
    assertTrue(persistence.dump());
    assertEquals(1, memory.saves());
    tables.tables = List.of(new TableRows(EMPTY, List.of(EMPTY.row(8))));
    assertTrue(persistence.dump());
    assertEquals(2, memory.saves());
    assertEquals(List.of(EMPTY.row(8)), memory.last().sections().get(0).rows("empty"));

    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence toFile = new Persistence(db, store);
    assertTrue(toFile.dump());
    Files.delete(store.file());
    assertTrue(toFile.dump());
    assertEquals(saved(db), saved(loaded(store)));
  }

  /** Changing one module's section leaves the others' tables alone. */
  @Test
  void onlyChangedSectionsAreWritten() throws IOException {
    newGame();
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(db, store);
    Tables mail = new Tables(List.of(new TableRows(EMPTY, List.of(EMPTY.row(1)))));
    Tables notes = new Tables(List.of(new TableRows(NOTE, List.of(NOTE.row("a", 1, null)))));
    persistence.attach("mail", mail);
    persistence.attach("notes", notes);
    assertTrue(persistence.dump());
    // another table of its own, one fewer than before
    mail.tables = List.of(new TableRows(NOTE, List.of(NOTE.row("b", 2, "x"))));
    assertTrue(persistence.dump());
    Snapshot again = store.load().orElseThrow();
    assertEquals(
        List.of(new Section("mail", mail.tables), new Section("notes", notes.tables)),
        again.sections());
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

  /**
   * The values other objects have of a deleted attribute go with it, though those objects haven't
   * changed: the dump would be unreadable, or give them to the next attribute with that number.
   */
  @Test
  void deletingAnAttributeDropsItsValuesFromTheLastDump() throws IOException {
    newGame();
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(db, store);
    type("@create Box", "&temp box=gone", "&kept box=here");
    assertTrue(persistence.dump());
    type("@attribute/delete temp");
    assertTrue(persistence.dump());
    Database again = loaded(store);
    assertEquals(saved(db), saved(again));
    assertTrue(again.changedObjects().isEmpty());
    assertEquals("here", again.get(2).getAttribute(again.attributes().lookup("KEPT")).text());
  }

  @Test
  void changedAttributeDefinitionsAreSaved() throws IOException {
    newGame();
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(db, store);
    type("@create Box", "&one box=1", "&two box=2", "&three box=3");
    assertTrue(persistence.dump());
    type(
        "@attribute/rename one=uno",
        "@attribute/access two=wizard",
        "@attribute/delete three",
        "&three box=again",
        "&four box=4");
    assertTrue(persistence.dump());
    assertTrue(db.attributes().changedDefinitions().isEmpty());
    Database again = loaded(store);
    assertEquals(saved(db), saved(again));
    assertTrue(again.attributes().changedDefinitions().isEmpty());
    assertEquals("1", again.get(2).getAttribute(again.attributes().lookup("UNO")).text());
  }

  @Test
  void aDumpWithValuesOfUnknownAttributesLoadsWithoutThem() throws IOException {
    newGame();
    type("@create Box", "&temp box=gone", "@create Other");
    MemoryStore store = new MemoryStore(new Snapshot(List.of(), Snapshots.objects(db), List.of()));
    Database again = new Database();
    Persistence persistence = new Persistence(again, store);
    assertTrue(persistence.load());
    assertTrue(
        again.get(2).getAttributes().keySet().stream().allMatch(a -> a.id() < 256), "still there");
    assertEquals(BitSet.valueOf(new long[] {1 << 2}), again.changedObjects());
    // a new attribute gets the number: the old value must be gone by then
    int number = again.attributes().getOrCreate("NEW").orElseThrow().id();
    assertEquals(db.attributes().lookup("TEMP").id(), number);
    assertTrue(persistence.dump());
    assertEquals(saved(again), saved(loaded(store)));
  }

  /** A section handler over fixed tables, remembering what it loaded. */
  private static final class Tables implements SectionHandler {
    List<TableRows> tables;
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

  @Test
  void repeatedValuesShareOneInstanceOnceLoaded(@TempDir Path dir) throws Exception {
    Database db = new Database();
    Players.makeMinimal(db);
    AttributeDefinition definition = db.attributes().getOrCreate("SHARED").orElseThrow();
    for (int i = 0; i < 2; i++) {
      db.get(i)
          .setAttribute(
              definition,
              AttributeValue.builder()
                  .text(new String("1"))
                  .flags(EnumSet.of(AttributeFlag.VISUAL))
                  .build());
    }
    SqliteStore store = new SqliteStore(dir.resolve("shared.db"));
    assertTrue(new Persistence(db, store).dump());
    Database loaded = new Database();
    assertTrue(new Persistence(loaded, store).load());
    AttributeDefinition reloaded = loaded.attributes().lookup("SHARED");
    AttributeValue first = loaded.get(0).getAttribute(reloaded);
    AttributeValue second = loaded.get(1).getAttribute(reloaded);
    assertSame(first.text(), second.text());
    assertSame(first.flags(), second.flags());
    assertEquals(Set.of(AttributeFlag.VISUAL), first.flags());
    assertThrows(UnsupportedOperationException.class, () -> first.flags().add(AttributeFlag.DARK));
  }
}
