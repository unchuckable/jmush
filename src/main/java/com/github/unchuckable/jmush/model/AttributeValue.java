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

  /** A plain value: no explicit owner, no instance flags. */
  public static AttributeValue of(String text) {
    return new AttributeValue(text, null, Set.of());
  }

  public boolean hasFlag(AttributeFlag flag) {
    return flags.contains(flag);
  }
}
