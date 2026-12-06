package com.github.unchuckable.jmush.persist;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The shape of one kind of record a module saves (see {@link SectionHandler}): a name (lowercase
 * letters, digits and underscores, starting with a letter) and its columns. Storage-neutral: the
 * SQLite store makes each one a table of its own, named {@code <section>_<table>}.
 */
public record Table(String name, List<Column> columns) {

  public Table {
    if (!Column.NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad table name: " + name);
    }
    columns = List.copyOf(columns);
    if (columns.isEmpty()) {
      throw new IllegalArgumentException("table " + name + " has no columns");
    }
    Set<String> seen = new HashSet<>();
    for (Column c : columns) {
      if (!seen.add(c.name())) {
        throw new IllegalArgumentException("table " + name + " has two columns " + c.name());
      }
    }
  }

  public static Table of(String name, Column... columns) {
    return new Table(name, List.of(columns));
  }

  /** A row of this table: one value per column, in column order. */
  public Row row(Object... values) {
    return new Row(this, values);
  }

  /** The position of {@code column}, or -1. */
  public int indexOf(String column) {
    for (int i = 0; i < columns.size(); i++) {
      if (columns.get(i).name().equals(column)) {
        return i;
      }
    }
    return -1;
  }
}
