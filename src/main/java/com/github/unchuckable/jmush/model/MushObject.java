package com.github.unchuckable.jmush.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * A mutable game object: dbref, name, flags, powers, and a flat string attribute map. Setters
 * mutate this object and return {@code this} for chaining. Flag and power sets are owned by the
 * object: the getters return unmodifiable views, and the bulk setters copy their argument -- so the
 * only way to change them is through this class.
 */
public class MushObject {

  private DbRef dbRef = DbRef.NOTHING;
  private String name;

  private final EnumSet<Power> powers = EnumSet.noneOf(Power.class);
  private final EnumSet<Flag> flags = EnumSet.noneOf(Flag.class);

  private final Map<String, String> attributes = new HashMap<>();

  public MushObject setDbRef(DbRef dbRef) {
    this.dbRef = dbRef;
    return this;
  }

  /** Defaults to {@link DbRef#NOTHING} until set. */
  public DbRef getDbRef() {
    return dbRef;
  }

  public MushObject setName(String name) {
    this.name = name;
    return this;
  }

  public String getName() {
    return this.name;
  }

  /** Replaces all flags with a copy of {@code flags}. */
  public MushObject setFlags(Set<Flag> flags) {
    this.flags.clear();
    this.flags.addAll(flags);
    return this;
  }

  public MushObject addFlag(Flag flag) {
    this.flags.add(flag);
    return this;
  }

  /** An unmodifiable view; it reflects later changes made through this object. */
  public Set<Flag> getFlags() {
    return Collections.unmodifiableSet(flags);
  }

  public boolean hasFlag(Flag flag) {
    return this.flags.contains(flag);
  }

  /** Replaces all powers with a copy of {@code powers}. */
  public MushObject setPowers(Set<Power> powers) {
    this.powers.clear();
    this.powers.addAll(powers);
    return this;
  }

  public MushObject addPower(Power power) {
    this.powers.add(power);
    return this;
  }

  /** An unmodifiable view; it reflects later changes made through this object. */
  public Set<Power> getPowers() {
    return Collections.unmodifiableSet(powers);
  }

  public boolean hasPower(Power power) {
    return this.powers.contains(power);
  }

  public String getAttribute(String key) {
    return attributes.get(key);
  }

  public MushObject setAttribute(String key, String value) {
    this.attributes.put(key, value);
    return this;
  }
}
