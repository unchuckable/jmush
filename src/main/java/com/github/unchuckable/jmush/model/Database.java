package com.github.unchuckable.jmush.model;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * The object graph plus its {@link AttributeTable} -- C's {@code db[]} and attribute tables. An
 * in-memory first slice of Phase 2's persistence interface: objects by dbref, nothing more yet.
 */
public final class Database {

  /** {@code GOD}: object #1, which no permission check restricts. */
  public static final DbRef GOD = DbRef.of(1);

  private final Map<DbRef, MushObject> objects = new HashMap<>();
  private final AttributeTable attributes = new AttributeTable();

  /** Adds (or replaces) {@code object} under its dbref. */
  public Database add(MushObject object) {
    objects.put(object.getDbRef(), object);
    return this;
  }

  /** The object with {@code ref}, or {@code null}. */
  public MushObject get(DbRef ref) {
    return objects.get(ref);
  }

  /** All objects, in no particular order. */
  public Collection<MushObject> objects() {
    return Collections.unmodifiableCollection(objects.values());
  }

  /** C's {@code Good_obj}: an existing object whose type isn't garbage. */
  public boolean isGood(DbRef ref) {
    MushObject object = objects.get(ref);
    return object != null && object.getType().isGood();
  }

  public AttributeTable attributes() {
    return attributes;
  }
}
