package com.github.unchuckable.jmush.persist;

import java.util.List;

/** A {@link Table} with the rows saved in it, in order; each row must be of that table. */
public record TableRows(Table table, List<Row> rows) {

  public TableRows {
    rows = List.copyOf(rows);
    for (Row row : rows) {
      if (!row.table().equals(table)) {
        throw new IllegalArgumentException(
            "a row of " + row.table().name() + " among the rows of " + table.name());
      }
    }
  }
}
