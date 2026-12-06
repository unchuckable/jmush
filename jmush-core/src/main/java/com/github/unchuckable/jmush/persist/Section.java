package com.github.unchuckable.jmush.persist;

import java.util.ArrayList;
import java.util.List;

/**
 * A module's saved state: its name and rows of strings, in the module's own layout (see {@link
 * SectionHandler}).
 */
public record Section(String name, List<List<String>> rows) {

  public Section {
    List<List<String>> copy = new ArrayList<>(rows.size());
    for (List<String> row : rows) {
      copy.add(List.copyOf(row));
    }
    rows = List.copyOf(copy);
  }
}
