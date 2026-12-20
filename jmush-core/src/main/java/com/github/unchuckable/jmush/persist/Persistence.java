package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Dumps;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.event.Level;

/**
 * A database's saving, over a {@link Store}: {@link #load()} once at startup, then {@link #attach}
 * for each module's section, then {@link #dump()} at every dump ({@link Dumps}, so commands and the
 * server reach it through {@code db.dumps()}). A dump saves the objects marked as changed ({@code
 * Database.changedObjects}) and clears the marks only once the store has the new dump; sections of
 * modules that aren't loaded are kept and written back unchanged.
 */
public final class Persistence implements Dumps {

  private final Database db;
  private final Store store;
  private final Map<String, SectionHandler> handlers = new LinkedHashMap<>();
  // loaded sections no module has claimed (yet), written back as they are
  private final Map<String, Section> unclaimed = new LinkedHashMap<>();
  // nothing was loaded: the first dump must write everything
  private boolean fresh = true;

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
    fresh = false;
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

  /** What a dump now would save. */
  Changes changes(BitSet changed) {
    return new Changes(
        fresh,
        Snapshots.definitions(db),
        Snapshots.objects(db, changed),
        sections(),
        () -> new Snapshot(Snapshots.definitions(db), Snapshots.objects(db), sections()));
  }

  private List<Section> sections() {
    List<Section> sections = new ArrayList<>();
    for (Map.Entry<String, SectionHandler> e : handlers.entrySet()) {
      sections.add(new Section(e.getKey(), e.getValue().save(db)));
    }
    sections.addAll(unclaimed.values());
    return sections;
  }

  /**
   * Writes everything into {@code other} as a fresh dump (C's crash dump), leaving the marks and
   * this persistence's own store alone; whether it worked (a failure is logged).
   */
  public boolean dumpAll(Store other) {
    Changes all = changes(db.changedObjects());
    try {
      other.save(new Changes(true, all.definitions(), all.objects(), all.sections(), all.full()));
    } catch (IOException | RuntimeException e) {
      failed(e);
      return false;
    }
    return true;
  }

  /**
   * Saves the changes since the last dump; on failure (logged) they stay marked for the next.
   *
   * @return whether the store has the new dump
   */
  @Override
  public boolean dump() {
    BitSet changed = db.changedObjects();
    long started = System.nanoTime();
    try {
      store.save(changes(changed));
    } catch (IOException | RuntimeException e) {
      failed(e);
      return false;
    }
    db.clearChanged(changed);
    fresh = false;
    GameLog.at(db.config(), LogCategory.CHECKPOINTS)
        .addKeyValue("objects", changed.cardinality())
        .addKeyValue("millis", (System.nanoTime() - started) / 1_000_000)
        .log("dumped");
    return true;
  }

  private void failed(Exception e) {
    GameLog.at(db.config(), LogCategory.SERVER, Level.ERROR).setCause(e).log("dump failed");
  }
}
