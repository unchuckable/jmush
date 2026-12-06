package com.github.unchuckable.jmush.persist;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A module's saved state: the module's name (lowercase letters and digits, starting with a letter;
 * not one of the core's own {@link #RESERVED} names) and its tables, each with its rows (see {@link
 * SectionHandler}).
 */
public record Section(String name, List<TableRows> tables) {

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]{0,30}");

  /** Names the core's own data uses (the SQLite store's tables start with them). */
  public static final Set<String> RESERVED = Set.of("meta", "attribute", "object", "section");

  public Section {
    checkName(name);
    tables = List.copyOf(tables);
    Set<String> seen = new HashSet<>();
    for (TableRows t : tables) {
      if (!seen.add(t.table().name())) {
        throw new IllegalArgumentException(
            "section " + name + " has two tables " + t.table().name());
      }
    }
  }

  /** Throws {@link IllegalArgumentException} unless {@code name} can name a section. */
  public static void checkName(String name) {
    if (!NAME.matcher(name).matches() || RESERVED.contains(name)) {
      throw new IllegalArgumentException("bad section name: " + name);
    }
  }

  /** The saved rows of the table called {@code table}; none if it wasn't saved. */
  public List<Row> rows(String table) {
    for (TableRows t : tables) {
      if (t.table().name().equals(table)) {
        return t.rows();
      }
    }
    return List.of();
  }
}
