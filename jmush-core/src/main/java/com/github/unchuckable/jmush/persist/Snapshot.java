package com.github.unchuckable.jmush.persist;

import java.util.List;

/**
 * The whole saved state: the user-defined attributes, every object (by dbref, ascending) and the
 * module sections.
 */
public record Snapshot(
    List<DefinitionRecord> definitions, List<ObjectRecord> objects, List<Section> sections) {

  public Snapshot {
    definitions = List.copyOf(definitions);
    objects = List.copyOf(objects);
    sections = List.copyOf(sections);
  }
}
