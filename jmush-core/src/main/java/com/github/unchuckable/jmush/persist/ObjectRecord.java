package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.util.List;
import java.util.Set;

/**
 * One object as saved: C's {@code struct object} fields as {@code MushObject} holds them, its flags
 * and powers (without the runtime-only CONNECTED) and its own attribute values in their per-object
 * order. Built with {@link #builder()}.
 */
public record ObjectRecord(
    DbRef dbRef,
    String name,
    ObjectType type,
    DbRef owner,
    DbRef parent,
    DbRef zone,
    DbRef location,
    DbRef contents,
    DbRef exits,
    DbRef next,
    DbRef link,
    int pennies,
    Set<Flag> flags,
    Set<Power> powers,
    List<AttributeRecord> attributes) {

  public ObjectRecord {
    flags = Set.copyOf(flags);
    powers = Set.copyOf(powers);
    attributes = List.copyOf(attributes);
  }

  public static Builder builder() {
    return new Builder();
  }

  /** Builds a record; references default to NOTHING, the rest to empty. */
  public static final class Builder {
    private DbRef dbRef = DbRef.NOTHING;
    private String name = "";
    private ObjectType type = ObjectType.THING;
    private DbRef owner = DbRef.NOTHING;
    private DbRef parent = DbRef.NOTHING;
    private DbRef zone = DbRef.NOTHING;
    private DbRef location = DbRef.NOTHING;
    private DbRef contents = DbRef.NOTHING;
    private DbRef exits = DbRef.NOTHING;
    private DbRef next = DbRef.NOTHING;
    private DbRef link = DbRef.NOTHING;
    private int pennies;
    private Set<Flag> flags = Set.of();
    private Set<Power> powers = Set.of();
    private List<AttributeRecord> attributes = List.of();

    private Builder() {}

    public Builder dbRef(DbRef dbRef) {
      this.dbRef = dbRef;
      return this;
    }

    public Builder name(String name) {
      this.name = name;
      return this;
    }

    public Builder type(ObjectType type) {
      this.type = type;
      return this;
    }

    public Builder owner(DbRef owner) {
      this.owner = owner;
      return this;
    }

    public Builder parent(DbRef parent) {
      this.parent = parent;
      return this;
    }

    public Builder zone(DbRef zone) {
      this.zone = zone;
      return this;
    }

    public Builder location(DbRef location) {
      this.location = location;
      return this;
    }

    public Builder contents(DbRef contents) {
      this.contents = contents;
      return this;
    }

    public Builder exits(DbRef exits) {
      this.exits = exits;
      return this;
    }

    public Builder next(DbRef next) {
      this.next = next;
      return this;
    }

    public Builder link(DbRef link) {
      this.link = link;
      return this;
    }

    public Builder pennies(int pennies) {
      this.pennies = pennies;
      return this;
    }

    public Builder flags(Set<Flag> flags) {
      this.flags = flags;
      return this;
    }

    public Builder powers(Set<Power> powers) {
      this.powers = powers;
      return this;
    }

    public Builder attributes(List<AttributeRecord> attributes) {
      this.attributes = attributes;
      return this;
    }

    public ObjectRecord build() {
      return new ObjectRecord(
          dbRef,
          name,
          type,
          owner,
          parent,
          zone,
          location,
          contents,
          exits,
          next,
          link,
          pennies,
          flags,
          powers,
          attributes);
    }
  }
}
