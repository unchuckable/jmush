package com.github.unchuckable.jmush.persist;

import java.util.Arrays;

/**
 * One saved record of a module: a value per column of its {@link Table}, checked against the
 * columns' kinds when it is made. Read by column name, so a module reading an older dump's rows
 * gets its columns by name, wherever they are.
 */
public final class Row {

  private final Table table;
  private final Object[] values;

  Row(Table table, Object... values) {
    if (values.length != table.columns().size()) {
      throw new IllegalArgumentException(
          "table "
              + table.name()
              + " has "
              + table.columns().size()
              + " columns, not "
              + values.length);
    }
    this.table = table;
    this.values = new Object[values.length];
    for (int i = 0; i < values.length; i++) {
      this.values[i] = table.columns().get(i).check(values[i]);
    }
  }

  public Table table() {
    return table;
  }

  /** The value in column {@code index}: a {@link String}, a {@link Long} or {@code null}. */
  public Object get(int index) {
    return values[index];
  }

  private Object value(String column) {
    int index = table.indexOf(column);
    if (index < 0) {
      throw new IllegalArgumentException("table " + table.name() + " has no column " + column);
    }
    return values[index];
  }

  /** A text column's value ({@code null} if it is empty). */
  public String text(String column) {
    Object value = value(column);
    if (value != null && !(value instanceof String)) {
      throw new IllegalArgumentException("column " + column + " doesn't hold text");
    }
    return (String) value;
  }

  /** An integer column's value, which must be there and fit an {@code int}. */
  public int integer(String column) {
    if (!(value(column) instanceof Long value)) {
      throw new IllegalArgumentException("column " + column + " doesn't hold an integer");
    }
    return Math.toIntExact(value);
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof Row r && table.equals(r.table) && Arrays.equals(values, r.values);
  }

  @Override
  public int hashCode() {
    return 31 * table.hashCode() + Arrays.hashCode(values);
  }

  @Override
  public String toString() {
    return table.name() + Arrays.toString(values);
  }
}
