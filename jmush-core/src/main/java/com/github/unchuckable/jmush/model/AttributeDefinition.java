package com.github.unchuckable.jmush.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * An attribute <em>definition</em> -- C's {@code ATTR}/{@code VATTR}: a name and definition flags,
 * global to a database. Compared by identity: an object's stored value points at the definition
 * itself, which is what C's attribute number does. So renaming a definition carries every stored
 * value along, and deleting one and re-creating the name yields a <em>new</em> definition that the
 * old values (still pointing at the old one) don't belong to -- both as in C.
 *
 * <p>{@link #id()} is a stable number for persistence and import only (see {@link AttributeTable});
 * nothing in-memory keys on it, and softcode never sees it.
 */
public final class AttributeDefinition {

  private final int id;
  private String name;
  private Set<AttributeFlag> flags;

  /** Of a user-defined attribute: whether its table finds it by its name. */
  private boolean reachable = true;

  AttributeDefinition(int id, String name, Set<AttributeFlag> flags) {
    this.id = id;
    this.name = name;
    this.flags = Collections.unmodifiableSet(EnumSet.copyOf(withNone(flags)));
  }

  private static Set<AttributeFlag> withNone(Set<AttributeFlag> flags) {
    return flags.isEmpty() ? EnumSet.noneOf(AttributeFlag.class) : flags;
  }

  public int id() {
    return id;
  }

  /** The display name: mixed case for built-ins ({@code Desc}), uppercase for user-defined. */
  public String name() {
    return name;
  }

  void rename(String newName) {
    this.name = newName;
  }

  /** Kept by {@link AttributeTable}, for {@link AttributeTable#isCurrent}. */
  boolean isReachable() {
    return reachable;
  }

  void setReachable(boolean reachable) {
    this.reachable = reachable;
  }

  /** {@code @attribute/access}: through {@link AttributeTable#setFlags}, user definitions only. */
  void setFlags(Set<AttributeFlag> flags) {
    this.flags = Collections.unmodifiableSet(EnumSet.copyOf(withNone(flags)));
  }

  public Set<AttributeFlag> flags() {
    return flags;
  }

  public boolean hasFlag(AttributeFlag flag) {
    return flags.contains(flag);
  }

  @Override
  public String toString() {
    return name;
  }
}
