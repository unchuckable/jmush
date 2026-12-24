package com.github.unchuckable.jmush.model;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import com.google.common.collect.Sets;
import java.util.Set;

/**
 * One attribute value stored on an object: its text, the owner recorded with it, and its
 * <em>instance</em> flags (e.g. {@link AttributeFlag#VISUAL} set with {@code @set
 * obj/attr=visual}).
 *
 * @param owner the explicitly recorded owner, or {@code null} for none -- C then takes the owner of
 *     the object being <em>read</em> (see {@code AttributeAccess}), which for an inherited value is
 *     the child, not the parent holding it
 */
public record AttributeValue(
    String text, DbRef owner, Set<AttributeFlag> flags, AttributeScript script) {

  /** A value that is plain text. */
  public AttributeValue(String text, DbRef owner, Set<AttributeFlag> flags) {
    this(text, owner, flags, null);
  }

  public AttributeValue {
    // hundreds of thousands of values, and a handful of combinations of flags
    flags = FLAG_SETS.intern(Sets.immutableEnumSet(flags));
  }

  // Strong on purpose, for now: it holds only combinations of AttributeFlag (16 in a large real
  // database), though one that has gone out of use stays until restart. Should that ever matter,
  // Interners.newWeakInterner() is the change.
  private static final Interner<ImmutableSet<AttributeFlag>> FLAG_SETS =
      Interners.newStrongInterner();

  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a value. Either give the owner directly ({@link Builder#owner}, {@code null} meaning
   * "none recorded"), or say who stored it on what ({@link Builder#setterOwner} + {@link
   * Builder#objectOwner}) to get the owner C's {@code atr_add}/{@code atr_encode} would record:
   * explicitly only if it differs from the object's owner <em>or</em> any instance flag is set.
   * That distinction is observable through inheritance -- an unrecorded owner becomes the
   * <em>reading</em> object's owner (see {@code AttributeAccess.getInherited}), a recorded one
   * stays. Text defaults to {@code ""}, flags to none.
   */
  public static final class Builder {
    private String text = "";
    private DbRef owner;
    private Set<AttributeFlag> flags = Set.of();
    private DbRef setterOwner;
    private DbRef objectOwner;
    private AttributeScript script;

    private Builder() {}

    /** The value is this script, its text the encoded form; {@code null}: plain text. */
    public Builder script(AttributeScript script) {
      this.script = script;
      return this;
    }

    public Builder text(String text) {
      this.text = text;
      return this;
    }

    /** The explicitly recorded owner ({@code null}: none). Not combinable with setterOwner. */
    public Builder owner(DbRef owner) {
      this.owner = owner;
      return this;
    }

    public Builder flags(Set<AttributeFlag> flags) {
      this.flags = flags;
      return this;
    }

    /** The owner of whoever set the value ({@code Owner(player)} in C's {@code atr_add}). */
    public Builder setterOwner(DbRef setterOwner) {
      this.setterOwner = setterOwner;
      return this;
    }

    /** The owner of the object the value is stored on; required with {@link #setterOwner}. */
    public Builder objectOwner(DbRef objectOwner) {
      this.objectOwner = objectOwner;
      return this;
    }

    public AttributeValue build() {
      String stored = script == null ? text : script.encoded();
      if (setterOwner == null) {
        return new AttributeValue(stored, owner, flags, script);
      }
      if (owner != null || objectOwner == null) {
        throw new IllegalStateException(
            "setterOwner needs objectOwner, and can't be combined with an explicit owner");
      }
      boolean explicit = !setterOwner.equals(objectOwner) || !flags.isEmpty();
      return new AttributeValue(stored, explicit ? setterOwner : null, flags, script);
    }
  }

  /** A plain value: no explicit owner, no instance flags. */
  public static AttributeValue of(String text) {
    return new AttributeValue(text, null, Set.of());
  }

  public boolean hasFlag(AttributeFlag flag) {
    return flags.contains(flag);
  }
}
