package com.github.unchuckable.jmush.sql;

import java.sql.Connection;
import java.sql.SQLException;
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
    String url =
        "jdbc:mariadb://" + host + "/" + database + (options.isEmpty() ? "" : "?" + options);
    Connection connection = new org.mariadb.jdbc.Driver().connect(url, properties);
    if (connection == null) {
      throw new SQLException("Not a MariaDB/MySQL address: " + host);
    }
    return connection;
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
