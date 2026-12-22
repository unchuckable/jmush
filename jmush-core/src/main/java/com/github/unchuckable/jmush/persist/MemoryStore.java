package com.github.unchuckable.jmush.persist;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
  public boolean exists() {
    return last != null;
  }

  @Override
  public void save(Snapshot all) {
    last = all;
    saves++;
  }

  @Override
  public void update(Changes changes) {
    TreeMap<Integer, DefinitionRecord> definitions = new TreeMap<>();
    for (DefinitionRecord d : last.definitions()) {
      definitions.put(d.id(), d);
    }
    for (DefinitionRecord d : changes.definitions()) {
      definitions.put(d.id(), d);
    }
    definitions.keySet().removeAll(changes.deletedDefinitions());
    TreeMap<Integer, ObjectRecord> objects = new TreeMap<>();
    for (ObjectRecord r : last.objects()) {
      objects.put(r.dbRef().number(), r);
    }
    for (ObjectRecord r : changes.objects()) {
      objects.put(r.dbRef().number(), r);
    }
    Map<String, Section> sections = new LinkedHashMap<>();
    for (Section s : last.sections()) {
      sections.put(s.name(), s);
    }
    for (Section s : changes.sections()) {
      sections.put(s.name(), s);
    }
    last =
        new Snapshot(
            new ArrayList<>(definitions.values()),
            new ArrayList<>(objects.values()),
            new ArrayList<>(sections.values()));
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
