package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.DbRef;
import java.util.Set;

/**
 * One attribute value as saved: the definition's id ({@code AttributeDefinition.id()}, the
 * built-ins' {@code attrs.h} numbers), the text, the explicitly recorded owner ({@code null}: none,
 * as {@code AttributeValue}), the instance flags and whether the text is an encoded script.
 */
public record AttributeRecord(
    int attribute, String text, DbRef owner, Set<AttributeFlag> flags, boolean script) {

  /** A value that is plain text. */
  public AttributeRecord(int attribute, String text, DbRef owner, Set<AttributeFlag> flags) {
    this(attribute, text, owner, flags, false);
  }

  public AttributeRecord {
    flags = Set.copyOf(flags);
  }
}
