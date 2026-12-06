package com.github.unchuckable.jmush.persist;

import java.util.List;
import java.util.function.Supplier;

/**
 * What one dump saves: the objects changed since the last successful dump, plus the attribute
 * definitions and module sections, which are always saved whole. {@code fresh} means there is no
 * earlier dump of this state to build on (nothing was loaded): the store must write everything,
 * from {@link #full()}, which a store that can't apply changes (a plain file) uses every time.
 */
public record Changes(
    boolean fresh,
    List<DefinitionRecord> definitions,
    List<ObjectRecord> objects,
    List<Section> sections,
    Supplier<Snapshot> full) {

  public Changes {
    definitions = List.copyOf(definitions);
    objects = List.copyOf(objects);
    sections = List.copyOf(sections);
  }
}
