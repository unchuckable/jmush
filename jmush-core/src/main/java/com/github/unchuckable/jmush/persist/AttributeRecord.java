package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.DbRef;
import java.util.Set;

/**
 * One attribute value as saved: the definition's id ({@code AttributeDefinition.id()}, the
 * built-ins' {@code attrs.h} numbers), the text, the explicitly recorded owner ({@code null}: none,
 * as {@code AttributeValue}) and the instance flags.
 */
public record AttributeRecord(int attribute, String text, DbRef owner, Set<AttributeFlag> flags) {

  public AttributeRecord {
    flags = Set.copyOf(flags);
  }
}
