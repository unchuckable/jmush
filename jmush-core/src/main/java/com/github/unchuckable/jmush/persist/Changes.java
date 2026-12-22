package com.github.unchuckable.jmush.persist;

import java.util.List;
import java.util.Set;

/**
 * What one dump changes in the last: the attribute definitions made or changed since then and the
 * ids of deleted ones, the changed objects, and the module sections that changed (each whole;
 * others stay as they are). An object whose value's definition is deleted counts as changed, so no
 * saved value is left without its definition.
 */
public record Changes(
    List<DefinitionRecord> definitions,
    Set<Integer> deletedDefinitions,
    List<ObjectRecord> objects,
    List<Section> sections) {

  public Changes {
    definitions = List.copyOf(definitions);
    deletedDefinitions = Set.copyOf(deletedDefinitions);
    objects = List.copyOf(objects);
    sections = List.copyOf(sections);
  }

  /** Whether the last dump is still up to date. */
  public boolean isEmpty() {
    return definitions.isEmpty()
        && deletedDefinitions.isEmpty()
        && objects.isEmpty()
        && sections.isEmpty();
  }
}
