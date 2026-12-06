package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.AttributeFlag;
import java.util.Set;

/** A user-defined attribute as saved: its id, name and definition flags. */
public record DefinitionRecord(int id, String name, Set<AttributeFlag> flags) {

  public DefinitionRecord {
    flags = Set.copyOf(flags);
  }
}
