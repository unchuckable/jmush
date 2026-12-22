package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Dumps;
import com.github.unchuckable.jmush.model.MushObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.slf4j.event.Level;

/**
 * A database's saving, over a {@link Store}: {@link #load()} once at startup, then {@link #attach}
 * for each module's section, then a dump whenever the game wants one ({@link Dumps}, so commands
 * and the server reach it through {@code db.dumps()}): {@link #start} for one written while the
 * game goes on, {@link #dump()} for one to wait for.
 *
 * <p>Either way the game's thread only makes the records of what changed since the last dump -- the
 * objects and attribute definitions marked as changed, and the module sections if they differ --
 * and another thread hands them to the store: records never change, so the dump is the database as
 * it was at that moment. If the store fails, the changes are marked again for the next dump. A dump
 * without changes writes nothing. Sections of modules that aren't loaded are kept.
 *
 * <p>Everything here is called on the game's thread.
 */
public final class Persistence implements Dumps {

  private final Database db;
  private final Store store;
  private final Map<String, SectionHandler> handlers = new LinkedHashMap<>();
  // loaded sections no module has claimed (yet), written back as they are
  private final Map<String, Section> unclaimed = new LinkedHashMap<>();
  // the sections in the store's last dump; null if that isn't this database's: the next is whole
  private Map<String, Section> saved;
  // the dump another thread is writing, or null
  private Writing writing;

  /** A dump being written: the marks it took, and the sections the store has afterwards. */
  private record Writing(
      BitSet objects,
      Set<Integer> definitions,
      Map<String, Section> sections,
      CompletableFuture<Boolean> done) {}

  private interface Write {
    void run() throws IOException;
  }

  public Persistence(Database db, Store store) {
    this.db = db;
    this.store = store;
  }

  /**
   * Fills the (empty) database from the store's last dump; false, leaving it empty, if there is
   * none.
   *
   * @throws IOException if the dump can't be read
   * @throws IllegalArgumentException if it doesn't fit together
   */
  public boolean load() throws IOException {
    Optional<Snapshot> loaded = store.load();
    if (loaded.isEmpty()) {
      return false;
    }
    Snapshot snapshot = loaded.get();
    Snapshots.restore(db, snapshot.definitions(), snapshot.objects());
    for (Section section : snapshot.sections()) {
      unclaimed.put(section.name(), section);
    }
    saved = Map.copyOf(unclaimed);
    return true;
  }

  /** Loads and returns the unclaimed section {@code name} (tests). */
  Section loadedSection(String name) throws IOException {
    load();
    return unclaimed.get(name);
  }

  /**
   * Registers a module's state under {@code name}; if the loaded dump has that section, {@code
   * handler} loads it now.
   */
  public void attach(String name, SectionHandler handler) {
    Section.checkName(name);
    if (handlers.putIfAbsent(name, handler) != null) {
      throw new IllegalArgumentException("two sections named " + name);
    }
    Section saved = unclaimed.remove(name);
    if (saved != null) {
      handler.load(db, saved);
    }
  }

  private List<Section> sections() {
    List<Section> sections = new ArrayList<>();
    for (Map.Entry<String, SectionHandler> e : handlers.entrySet()) {
      sections.add(new Section(e.getKey(), e.getValue().save(db)));
    }
    sections.addAll(unclaimed.values());
    return sections;
  }

  private Snapshot snapshot(List<Section> sections) {
    return new Snapshot(Snapshots.definitions(db), Snapshots.objects(db), sections);
  }

  /** The objects with values of attributes that aren't defined any more. */
  private BitSet holdersOfDeleted() {
    BitSet holders = new BitSet();
    for (int i = 0; i < db.top(); i++) {
      MushObject object = db.get(i);
      if (object == null) {
        continue;
      }
      for (AttributeDefinition definition : object.getAttributes().keySet()) {
        if (!db.attributes().isDefined(definition)) {
          holders.set(i);
          break;
        }
      }
    }
    return holders;
  }

  /**
   * Writes everything into {@code other} as a first dump (C's crash dump), leaving the marks and
   * this persistence's own store alone (but for a dump still being written there, which it waits
   * for); whether it worked (a failure is logged).
   */
  public boolean dumpAll(Store other) {
    await();
    try {
      other.save(snapshot(sections()));
    } catch (IOException | RuntimeException e) {
      failed(e);
      return false;
    }
    return true;
  }

  /**
   * Saves the changes since the last dump and waits until they are written; on failure (logged)
   * they stay marked for the next.
   *
   * @return whether the store has the new dump
   */
  @Override
  public boolean dump() {
    start();
    return await();
  }

  @Override
  public void start() {
    await();
    long started = System.nanoTime();
    List<Section> sections = sections();
    BitSet objects = db.changedObjects();
    Set<Integer> definitions = db.attributes().changedDefinitions();
    Write write;
    if (saved == null || !store.exists()) {
      Snapshot all = snapshot(sections);
      write = () -> store.save(all);
    } else {
      Set<Integer> deleted = new HashSet<>(definitions);
      deleted.removeIf(id -> db.attributes().byId(id).isPresent());
      if (!deleted.isEmpty()) {
        // their values must go with them: the next start couldn't tell whose they were
        objects.or(holdersOfDeleted());
      }
      Changes changes =
          new Changes(
              Snapshots.definitions(db, definitions),
              deleted,
              Snapshots.objects(db, objects),
              sections.stream().filter(s -> !s.equals(saved.get(s.name()))).toList());
      if (changes.isEmpty()) {
        GameLog.at(db.config(), LogCategory.CHECKPOINTS).log("nothing to dump");
        return;
      }
      write = () -> store.update(changes);
    }
    Map<String, Section> byName = new LinkedHashMap<>();
    sections.forEach(s -> byName.put(s.name(), s));
    db.clearChanged(objects);
    db.attributes().clearChanged(definitions);
    long prepared = System.nanoTime();
    writing =
        new Writing(
            objects,
            definitions,
            byName,
            CompletableFuture.supplyAsync(
                () -> write(write, objects.cardinality(), started, prepared),
                Persistence::startThread));
  }

  /** A thread that doesn't keep a server that has failed from ending: {@link #await} does. */
  private static void startThread(Runnable task) {
    Thread thread = new Thread(task, "dump");
    thread.setDaemon(true);
    thread.start();
  }

  /** On the dump's own thread. */
  private boolean write(Write write, int objects, long started, long prepared) {
    try {
      write.run();
    } catch (IOException | RuntimeException | Error e) {
      failed(e);
      return false;
    }
    GameLog.at(db.config(), LogCategory.CHECKPOINTS)
        .addKeyValue("objects", objects)
        .addKeyValue("pauseMillis", (prepared - started) / 1_000_000)
        .addKeyValue("millis", (System.nanoTime() - started) / 1_000_000)
        .log("dumped");
    return true;
  }

  @Override
  public boolean running() {
    return writing != null && !writing.done().isDone();
  }

  /**
   * Waits for the dump being written, if any, and takes note of how it went: a failed one's changes
   * are marked again.
   *
   * @return false if it failed
   */
  public boolean await() {
    if (writing == null) {
      return true;
    }
    Writing last = writing;
    boolean worked = last.done().join();
    writing = null;
    if (worked) {
      saved = last.sections();
    } else {
      db.markChanged(last.objects());
      db.attributes().markChanged(last.definitions());
    }
    return worked;
  }

  private void failed(Throwable e) {
    GameLog.at(db.config(), LogCategory.SERVER, Level.ERROR).setCause(e).log("dump failed");
  }
}
