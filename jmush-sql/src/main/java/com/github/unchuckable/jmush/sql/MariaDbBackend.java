package com.github.unchuckable.jmush.sql;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * MariaDB Connector/J, which talks to MySQL servers as well. The driver is instantiated directly
 * rather than looked up through {@code DriverManager}, which doesn't see drivers in a module's own
 * class loader.
 */
final class MariaDbBackend implements SqlBackend {

  /** The connection-id prefix the driver puts before the server's message. */
  private static final Pattern CONNECTION_PREFIX = Pattern.compile("^\\(conn=\\d+\\) ");

  @Override
  public Connection connect(
      String host, String database, String user, String password, String options)
      throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", user);
    properties.setProperty("password", password);
    // mysql_affected_rows: rows changed, not rows matched (C connects without CLIENT_FOUND_ROWS)
    properties.setProperty("useAffectedRows", "true");
    String url =
        "jdbc:mariadb://" + host + "/" + database + (options.isEmpty() ? "" : "?" + options);
    Connection connection = new org.mariadb.jdbc.Driver().connect(url, properties);
    if (connection == null) {
      throw new SQLException("Not a MariaDB/MySQL address: " + host);
    }
    return connection;
  }

  /**
   * Character and binary columns as the bytes the server sent, which is what C's client hands over:
   * the driver would decode binary data as UTF-8 and write a {@code BIT} as {@code b'101'}. Other
   * types (numbers, dates) as the driver's text, which is the server's.
   */
  @Override
  public String field(ResultSet rs, int column, Charset charset) throws SQLException {
    switch (rs.getMetaData().getColumnType(column)) {
      case Types.CHAR,
          Types.VARCHAR,
          Types.LONGVARCHAR,
          Types.CLOB,
          Types.NCHAR,
          Types.NVARCHAR,
          Types.LONGNVARCHAR,
          Types.BINARY,
          Types.VARBINARY,
          Types.LONGVARBINARY,
          Types.BLOB,
          Types.BIT -> {
        byte[] bytes;
        try {
          bytes = rs.getBytes(column);
        } catch (SQLException e) {
          // a type the driver won't give bytes for (JSON): its text, which is UTF-8 on the wire
          return SqlBackend.super.field(rs, column, charset);
        }
        return bytes == null ? null : new String(bytes, charset);
      }
      default -> {
        return SqlBackend.super.field(rs, column, charset);
      }
    }
  }

  @Override
  public String message(SQLException e) {
    String message = SqlBackend.super.message(e);
    int query = message.indexOf("\nQuery is:");
    if (query >= 0) {
      message = message.substring(0, query);
    }
    return CONNECTION_PREFIX.matcher(message).replaceFirst("");
  }
}
