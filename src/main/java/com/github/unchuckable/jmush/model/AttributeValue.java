package com.github.unchuckable.jmush.model;

import java.util.Collections;
import java.util.EnumSet;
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
public record AttributeValue(String text, DbRef owner, Set<AttributeFlag> flags) {

  public AttributeValue {
    flags =
        Collections.unmodifiableSet(
            flags.isEmpty() ? EnumSet.noneOf(AttributeFlag.class) : EnumSet.copyOf(flags));
  }

  /**
   * The value C stores when an object owned by {@code setterOwner} sets {@code text} with instance
   * {@code flags} on an object owned by {@code objectOwner} ({@code atr_add} with {@code
   * Owner(player)}, encoded by {@code atr_encode}): the owner is recorded explicitly only if it
   * differs from the object's owner <em>or</em> any instance flag is set. The distinction is
   * observable through inheritance -- an unrecorded owner becomes the <em>reading</em> object's
   * owner (see {@code AttributeAccess.getInherited}), a recorded one stays.
   */
  public static AttributeValue stored(
      String text, DbRef setterOwner, Set<AttributeFlag> flags, DbRef objectOwner) {
    boolean explicit = !setterOwner.equals(objectOwner) || !flags.isEmpty();
    return new AttributeValue(text, explicit ? setterOwner : null, flags);
  }

  /** A plain value: no explicit owner, no instance flags. */
  public static AttributeValue of(String text) {
    return new AttributeValue(text, null, Set.of());
  }

  public boolean hasFlag(AttributeFlag flag) {
    return flags.contains(flag);
  }
}
