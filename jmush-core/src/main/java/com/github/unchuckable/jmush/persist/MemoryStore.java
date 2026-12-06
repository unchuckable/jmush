package com.github.unchuckable.jmush.persist;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * A {@link Store} in memory, for tests: it applies each save's changes to a copy of the last
 * snapshot, as the file stores do on disk.
 */
public final class MemoryStore implements Store {

  private Snapshot last;
  private int saves;

  public MemoryStore() {}

  /** A store whose last dump is {@code snapshot}. */
  public MemoryStore(Snapshot snapshot) {
    this.last = snapshot;
  }

  @Override
  public Optional<Snapshot> load() {
    return Optional.ofNullable(last);
  }

  @Override
  public void save(Changes changes) {
    if (changes.fresh() || last == null) {
      last = changes.full().get();
    } else {
      TreeMap<Integer, ObjectRecord> objects = new TreeMap<>();
      for (ObjectRecord r : last.objects()) {
        objects.put(r.dbRef().number(), r);
      }
      for (ObjectRecord r : changes.objects()) {
        objects.put(r.dbRef().number(), r);
      }
      last =
          new Snapshot(
              changes.definitions(), new ArrayList<>(objects.values()), changes.sections());
    }
    saves++;
  }

  /** The last dump, or {@code null}. */
  public Snapshot last() {
    return last;
  }

  /** How many saves this store has taken. */
  public int saves() {
    return saves;
  }

  /** The saved objects, for assertions. */
  public List<ObjectRecord> objects() {
    return last == null ? List.of() : last.objects();
  }
}
