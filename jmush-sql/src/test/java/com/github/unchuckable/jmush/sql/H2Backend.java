package com.github.unchuckable.jmush.sql;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * An in-memory H2 database in MySQL mode as the SQL server: the database name picks the H2
 * database, the host is ignored. Connections can be made to fail ({@link #down}) or broken ({@link
 * #kill}), as a server going away would.
 */
final class H2Backend implements SqlBackend {

  final List<Connection> connections = new ArrayList<>();
  int attempts;
  boolean down;

  @Override
  public Connection connect(
      String host, String database, String user, String password, String options)
      throws SQLException {
    attempts++;
    if (down) {
      throw new SQLException("Can't connect to server on '" + host + "'", "08001");
    }
    Connection c =
        DriverManager.getConnection(
            "jdbc:h2:mem:" + database + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    connections.add(c);
    return c;
  }

  /** Closes every connection handed out, behind the client's back. */
  void kill() throws SQLException {
    for (Connection c : connections) {
      c.close();
    }
  }

  @Override
  public boolean connectionLost(SQLException e) {
    // H2's "object already closed"
    return e.getErrorCode() == 90007 || SqlBackend.super.connectionLost(e);
  }
}
