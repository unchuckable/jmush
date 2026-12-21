package com.github.unchuckable.jmush.sql;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.event.Level;

/**
 * The game's one connection to its SQL server: {@code db_mysql.c}'s {@code sql_init}, {@code
 * sql_shutdown} and {@code sql_query}, on the game thread, blocking it as C does.
 *
 * <p>Differences from C: when the server has gone away in the middle of a query, C's retry loop
 * tests a pointer to the connection it has just freed, so it never reconnects and then queries the
 * freed connection; here it reconnects (up to three tries a second apart, as written) and tries the
 * query once more, reporting the first failure if that doesn't work. {@code sql_timeout} (jmush
 * only, off by default) cancels a query that runs longer ({@code Statement.cancel}, the server's
 * {@code KILL QUERY}), which then fails like any other. Text goes to the server as the game's bytes
 * read as UTF-8 and comes back the same way, which is what C's {@code utf8mb4} connection sees.
 */
public final class SqlConnection {

  /** C's {@code MYSQL_RETRY_TIMES}. */
  static final int RETRY_TIMES = 3;

  /** How the connection waits between attempts: a second each in C ({@code sleep(1)}). */
  @FunctionalInterface
  interface Sleeper {
    void sleep(long millis);
  }

  private static final Sleeper THREAD_SLEEP =
      millis -> {
        try {
          Thread.sleep(millis);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      };

  private final Database db;
  private final SqlBackend backend;
  private final Sleeper sleeper;
  private final String host;
  private final String database;
  private final String user;
  private final String password;
  private final String options;
  private final int timeoutSeconds;
  private Connection connection;
  private ScheduledExecutorService watchdog;

  SqlConnection(Database db, SqlBackend backend, Sleeper sleeper, Settings settings) {
    this.db = db;
    this.backend = backend;
    this.sleeper = sleeper == null ? THREAD_SLEEP : sleeper;
    this.host = settings.host();
    this.database = settings.database();
    this.user = settings.user();
    this.password = settings.password();
    this.options = settings.options();
    this.timeoutSeconds = settings.timeoutSeconds();
  }

  /** The directives read at startup ({@code sql_reconnect} is read live). */
  record Settings(
      String host,
      String database,
      String user,
      String password,
      String options,
      int timeoutSeconds) {}

  /** The game's connection, which the module keeps on the database. */
  public static SqlConnection of(Database db) {
    return db.extension(SqlConnection.class);
  }

  /** Whether there is a connection now. */
  public boolean connected() {
    return connection != null;
  }

  /**
   * {@code sql_init}: drops the connection there is and connects anew.
   *
   * @return whether it connected; without a host or a database it doesn't try
   */
  public boolean init() {
    if (host.isEmpty() || database.isEmpty()) {
      return false;
    }
    if (connection != null) {
      shutdown();
    }
    MushConfig config = db.config();
    try {
      connection = backend.connect(host, database, user, password, options);
    } catch (SQLException e) {
      GameLog.at(config, LogCategory.SERVER, Level.WARN)
          .addKeyValue("host", host)
          .addKeyValue("error", backend.message(e))
          .log("Failed to connect to the SQL server");
      return false;
    }
    GameLog.at(config, LogCategory.SERVER)
        .addKeyValue("host", host)
        .addKeyValue("database", database)
        .log("Connected to the SQL server");
    return true;
  }

  /** {@code sql_shutdown}: closes the connection, if there is one. */
  public void shutdown() {
    if (connection == null) {
      return;
    }
    try {
      connection.close();
    } catch (SQLException e) {
      // closing a broken connection: it's gone either way
    }
    connection = null;
    GameLog.at(db.config(), LogCategory.SERVER)
        .addKeyValue("host", host)
        .addKeyValue("database", database)
        .log("Disconnected from the SQL server");
  }

  /** {@code sql_reconnect}, read live as C reads {@code mudconf}: {@code @admin} changes it. */
  private boolean reconnect() {
    String value = db.config().display("sql_reconnect").value();
    return value != null && !value.isEmpty() && !value.equals("0");
  }

  /**
   * C's retry loop: up to {@link #RETRY_TIMES} attempts, a second before each. Without a host or a
   * database no attempt can succeed ({@link #init} doesn't even try), so it doesn't wait: C sleeps
   * the three seconds anyway, blocking the game for nothing (a deliberate divergence in timing
   * only).
   */
  private void retryInit() {
    if (host.isEmpty() || database.isEmpty()) {
      return;
    }
    for (int retries = 0; retries < RETRY_TIMES && connection == null; retries++) {
      sleeper.sleep(1000);
      init();
    }
  }

  /**
   * {@code sql_query} for {@code player}: runs {@code query} and appends its rows to {@code out}
   * ({@code sql()}), rows joined by {@code rowSeparator} and fields by {@code fieldSeparator}, or,
   * with {@code out} null, tells {@code player} each field ({@code @sql}). Failures tell the player
   * why and append {@code #-1}.
   */
  public void query(
      ExecutionContext ctx,
      MushObject player,
      String query,
      StringBuilder out,
      String rowSeparator,
      String fieldSeparator) {
    if (connection == null && reconnect()) {
      retryInit();
    }
    if (connection == null) {
      Notify.notify(ctx, player, "No SQL database connection.");
      fail(out);
      return;
    }
    if (query == null || query.isEmpty()) {
      return;
    }
    Charset charset = db.text().charset();
    String text = toServer(query, charset);
    Result result;
    try {
      result = execute(text, charset);
    } catch (SQLException e) {
      if (!backend.connectionLost(e)) {
        Notify.notify(ctx, player, fromServer(backend.message(e), charset));
        fail(out);
        return;
      }
      GameLog.at(db.config(), LogCategory.PROBLEMS)
          .addKeyValue("host", host)
          .log("The connection to the SQL server died");
      shutdown();
      retryInit();
      result = null;
      if (connection != null) {
        try {
          result = execute(text, charset);
        } catch (SQLException again) {
          e = again;
        }
      }
      if (result == null) {
        Notify.notify(ctx, player, fromServer(backend.message(e), charset));
        fail(out);
        return;
      }
    }
    if (result.rows == null) {
      if (result.touched > 0) {
        Notify.notify(
            ctx,
            player,
            "SQL query touched " + result.touched + (result.touched == 1 ? " row." : " rows."));
      }
      return;
    }
    List<String[]> rows = result.rows;
    if (out != null) {
      for (int i = 0; i < rows.size() && out.length() < Lbuf.MAX_LENGTH; i++) {
        if (i > 0) {
          Lbuf.appendTruncating(out, rowSeparator);
        }
        String[] row = rows.get(i);
        for (int j = 0; j < row.length; j++) {
          if (j > 0) {
            Lbuf.appendTruncating(out, fieldSeparator);
          }
          String value = cString(row[j]);
          if (value != null && !value.isEmpty()) {
            Lbuf.appendSafeStr(out, value);
          }
        }
      }
      return;
    }
    for (int i = 0; i < rows.size(); i++) {
      String[] row = rows.get(i);
      for (int j = 0; j < row.length; j++) {
        String value = cString(row[j]);
        Notify.notify(
            ctx,
            player,
            "Row "
                + (i + 1)
                + ", Field "
                + (j + 1)
                + ": "
                + (value != null && !value.isEmpty() ? value : "NULL"));
      }
    }
  }

  private static void fail(StringBuilder out) {
    if (out != null) {
      Lbuf.appendSafeStr(out, "#-1");
    }
  }

  /** A statement's outcome: its rows, or (for a statement without rows) the rows it changed. */
  private record Result(List<String[]> rows, int touched) {}

  private Result execute(String text, Charset charset) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      ScheduledFuture<?> cancel = scheduleCancel(statement);
      try {
        if (!statement.execute(text)) {
          return new Result(null, statement.getUpdateCount());
        }
        try (ResultSet rs = statement.getResultSet()) {
          ResultSetMetaData meta = rs.getMetaData();
          int fields = meta.getColumnCount();
          List<String[]> rows = new ArrayList<>();
          while (rs.next()) {
            String[] row = new String[fields];
            for (int j = 0; j < fields; j++) {
              row[j] = backend.field(rs, j + 1, charset);
            }
            rows.add(row);
          }
          return new Result(rows, -1);
        }
      } finally {
        if (cancel != null) {
          cancel.cancel(false);
        }
      }
    }
  }

  /** With {@code sql_timeout}: cancels {@code statement} once it has run that long. */
  private ScheduledFuture<?> scheduleCancel(Statement statement) {
    if (timeoutSeconds <= 0) {
      return null;
    }
    if (watchdog == null) {
      watchdog =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread thread = new Thread(r, "jmush-sql-timeout");
                thread.setDaemon(true);
                return thread;
              });
    }
    return watchdog.schedule(
        () -> {
          try {
            statement.cancel();
          } catch (SQLException e) {
            // finished or broken meanwhile: nothing left to cancel
          }
        },
        timeoutSeconds,
        TimeUnit.SECONDS);
  }

  /** A field as C's {@code char *} reads it: up to a NUL; null for SQL's NULL. */
  private static String cString(String value) {
    if (value == null) {
      return null;
    }
    int nul = value.indexOf('\0');
    return nul < 0 ? value : value.substring(0, nul);
  }

  /** The game's text ({@code charset}) as the server reads its bytes: UTF-8. */
  static String toServer(String text, Charset charset) {
    return charset.equals(StandardCharsets.UTF_8)
        ? text
        : new String(text.getBytes(charset), StandardCharsets.UTF_8);
  }

  /** The server's text as the game sees its UTF-8 bytes. */
  static String fromServer(String text, Charset charset) {
    return charset.equals(StandardCharsets.UTF_8)
        ? text
        : new String(text.getBytes(StandardCharsets.UTF_8), charset);
  }
}
