package com.github.unchuckable.jmush.persist;

import java.util.regex.Pattern;

/**
 * One column of a module's {@link Table}: a name (lowercase letters, digits and underscores,
 * starting with a letter), a kind, and whether it may be empty ({@code null}, which some state
 * tells from an empty string).
 */
public record Column(String name, Kind kind, boolean nullable) {

  /** What a column holds: {@link String}s or {@link Long}s. */
  public enum Kind {
    TEXT,
    INTEGER
  }

  static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

  public Column {
    if (!NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("bad column name: " + name);
    }
  }

  public static Column text(String name) {
    return new Column(name, Kind.TEXT, false);
  }

  public static Column integer(String name) {
    return new Column(name, Kind.INTEGER, false);
  }

  /** This column, allowing {@code null}. */
  public Column optional() {
    return new Column(name, kind, true);
  }

  /** {@code value} as this column stores it (integers as {@link Long}), or an exception. */
  Object check(Object value) {
    if (value == null) {
      if (!nullable) {
        throw new IllegalArgumentException("column " + name + " can't be null");
      }
      return null;
    }
    return switch (kind) {
      case TEXT -> {
        if (!(value instanceof String)) {
          throw new IllegalArgumentException("column " + name + " holds text, not " + value);
        }
        yield value;
      }
      case INTEGER ->
          switch (value) {
            case Long l -> l;
            case Integer i -> (long) i;
            case Short s -> (long) s;
            case Byte b -> (long) b;
            default ->
                throw new IllegalArgumentException(
                    "column " + name + " holds integers, not " + value);
          };
    };
  }
}
