package com.github.unchuckable.jmush.sql;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;

/**
 * What {@link SqlConnection} needs from a database driver: a connection, and the readings of its
 * failures that {@code db_mysql.c} takes from the MySQL client library. {@link MariaDbBackend} is
 * the server's; tests use an embedded database.
 */
public interface SqlBackend {

  /**
   * Connects to {@code database} on {@code host} as {@code user} ({@code mysql_real_connect}).
   *
   * @param options extra driver options ({@code sql_options}, jmush only), may be empty
   */
  Connection connect(String host, String database, String user, String password, String options)
      throws SQLException;

  /**
   * Field {@code column} of {@code rs}'s current row as the game's text ({@code charset}), the way
   * C's client reads it, or null for SQL's NULL. By default the driver's text, as the server's
   * UTF-8 bytes.
   */
  default String field(ResultSet rs, int column, Charset charset) throws SQLException {
    String value = rs.getString(column);
    return value == null ? null : SqlConnection.fromServer(value, charset);
  }

  /** The text C's {@code mysql_error} would give for {@code e}, which the player is told. */
  default String message(SQLException e) {
    return e.getMessage() == null ? "" : e.getMessage();
  }

  /**
   * Whether {@code e} says the connection is gone ({@code CR_SERVER_GONE_ERROR}): the server went
   * away, so the query is worth trying again on a new connection.
   */
  default boolean connectionLost(SQLException e) {
    String state = e.getSQLState();
    return e instanceof SQLNonTransientConnectionException
        || (state != null && state.startsWith("08"));
  }
}
