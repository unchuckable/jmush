package com.github.unchuckable.jmush.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * The module against a real MySQL server, with the real driver -- skipped unless {@code
 * JMUSH_MYSQL_HOST} names one ({@code host:port}; {@code JMUSH_MYSQL_USER}, {@code
 * JMUSH_MYSQL_PASSWORD}, {@code JMUSH_MYSQL_DATABASE}, default {@code root}, empty, {@code
 * Denver}). With {@code JMUSH_MYSQL_CLI} (a command running MySQL's own {@code mysql} client
 * against the same server, e.g. {@code docker exec <container> mysql -uroot -p<password>}), values
 * are also compared with what that client reads: it uses the text protocol of C's libmysqlclient,
 * so it shows what C's {@code sql()} got. Tables are made like production's (MyISAM, latin1).
 */
@EnabledIfEnvironmentVariable(named = "JMUSH_MYSQL_HOST", matches = ".+")
class MySqlServerTest {

  @TempDir Path dir;

  private final AtomicInteger sleeps = new AtomicInteger();
  private Game game;

  private static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isEmpty() ? fallback : value;
  }

  private static final String DATABASE = env("JMUSH_MYSQL_DATABASE", "Denver");

  private Game game(String extra) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(
        file,
        "sql_host "
            + env("JMUSH_MYSQL_HOST", "")
            + "\nsql_database "
            + DATABASE
            + "\nsql_username "
            + env("JMUSH_MYSQL_USER", "root")
            + "\nsql_password "
            + env("JMUSH_MYSQL_PASSWORD", "")
            + "\n"
            + extra);
    Database db = new Database(ConfigLoader.load(file));
    Players.makeMinimal(db);
    return Game.assemble(
        db, List.of(new SqlModule(new MariaDbBackend(), millis -> sleeps.incrementAndGet())));
  }

  @BeforeEach
  void connect() throws IOException {
    game = game("sql_timeout 2\n");
    assertTrue(SqlConnection.of(game.database()).connected(), "no connection");
    god("@sql DROP TABLE IF EXISTS jmush_check");
    god(
        "@sql CREATE TABLE jmush_check (id INT, subject VARCHAR(48), note TEXT, flag TINYINT(1),"
            + " bits BIT(3), amount DECIMAL(10,2), ratio DOUBLE, small FLOAT, day DATE, at"
            + " DATETIME, tm TIME, yr YEAR, raw BLOB, choice ENUM('a', 'b'), tags SET('x', 'y'), bin"
            + " VARBINARY(8)) ENGINE=MyISAM DEFAULT CHARSET=latin1");
    god(
        "@sql INSERT INTO jmush_check VALUES (1, CONCAT('caf', _latin1 X'E9'), 'plain', 1,"
            + " b'101', 12.50, 0.1 + 0.2, 1.1, '2026-12-21', '2026-12-21 22:15:41', '-01:02:03',"
            + " 2026, X'41004243', 'b', 'x,y', X'E9FF00E9'), (2, '', NULL, 0, b'0', -3.00, 1e300,"
            + " -0.5, NULL, NULL, NULL, NULL, NULL, NULL, '', ''), (3, 'x', 'y', NULL, NULL, NULL,"
            + " NULL, NULL, NULL, NULL, NULL, NULL, '', 'a', NULL, NULL)");
  }

  private MushObject god() {
    return game.database().get(Database.GOD);
  }

  private List<String> god(String line) {
    ExecutionContext ctx = game.processor().typed(god(), line);
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(god().getDbRef())) {
        lines.add(n.message());
      }
    }
    return lines;
  }

  private String sql(String query) {
    List<String> told = god("think [sql(" + query + ",|,~)]");
    return String.join("\n", told);
  }

  /** What MySQL's own client reads for {@code query}: rows by "|", fields by "~", NULL empty. */
  private static String cli(String query) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of(env("JMUSH_MYSQL_CLI", "").split(" ")));
    command.addAll(
        List.of(
            "--default-character-set=utf8mb4", "-N", "-B", "--raw", "-D", DATABASE, "-e", query));
    Process p = new ProcessBuilder(command).redirectErrorStream(false).start();
    byte[] out = p.getInputStream().readAllBytes();
    p.waitFor(30, TimeUnit.SECONDS);
    String text = new String(out, StandardCharsets.ISO_8859_1);
    if (text.endsWith("\n")) {
      text = text.substring(0, text.length() - 1);
    }
    List<String> rows = new ArrayList<>();
    for (String row : text.split("\n", -1)) {
      List<String> fields = new ArrayList<>();
      for (String field : row.split("\t", -1)) {
        String value = field.equals("NULL") ? "" : field;
        int nul = value.indexOf('\0');
        fields.add(nul < 0 ? value : value.substring(0, nul));
      }
      rows.add(String.join("~", fields));
    }
    return text.isEmpty() ? "" : String.join("|", rows);
  }

  @Test
  void valuesReadAsCsClientReadsThem() throws Exception {
    if (env("JMUSH_MYSQL_CLI", "").isEmpty()) {
      return;
    }
    String[] columns = {
      "id", "subject", "note", "flag", "bits", "amount", "ratio", "small", "day", "at", "tm", "yr",
      "raw", "choice", "tags", "bin"
    };
    List<String> differences = new ArrayList<>();
    for (String column : columns) {
      String query = "SELECT " + column + " FROM jmush_check ORDER BY id";
      String expected = cli(query);
      String actual = sql(query);
      if (!expected.equals(actual)) {
        differences.add(column + ": mysql " + show(expected) + " / jmush " + show(actual));
      }
    }
    for (String expression :
        new String[] {
          "NOW() - NOW()",
          "1/3",
          "PI()",
          "18446744073709551615",
          "0.1e0",
          "-0.0e0",
          "1e-7",
          "CAST('2026-01-01' AS DATETIME(3))",
          "TRUE",
          "NULL",
          "''",
          "X'00'",
          "CONVERT(_latin1 X'E9' USING utf8mb4)",
          "UNIX_TIMESTAMP('2026-01-01 00:00:00')",
          "X'E9FF'",
          "CAST(X'E9' AS BINARY(3))",
          "CAST('{\"a\": [1, 2.50]}' AS JSON)",
          "b'1'",
          "_latin1 X'E9'",
          "CAST(255 AS UNSIGNED)",
          "CAST(-1 AS SIGNED)",
          "1.0",
          "100.00",
          "1e20",
          "CAST(1.5 AS DECIMAL(10,4))",
          "SEC_TO_TIME(-1)",
          "MAKEDATE(2026, 1)",
          "CAST(NULL AS CHAR)",
          "INET_ATON('1.2.3.4')"
        }) {
      String query = "SELECT " + expression;
      String expected = cli(query);
      String actual = sql(query.replaceAll("([()\\[\\]{},%\\\\])", "\\\\$1"));
      if (!expected.equals(actual)) {
        differences.add(expression + ": mysql " + show(expected) + " / jmush " + show(actual));
      }
    }
    assertEquals(List.of(), differences);
  }

  private static String show(String s) {
    StringBuilder out = new StringBuilder("'");
    for (char c : s.toCharArray()) {
      out.append(c >= 32 && c < 127 ? String.valueOf(c) : String.format("<%02X>", (int) c));
    }
    return out.append("'").toString();
  }

  @Test
  void latin1TextComesBackAsUtf8Bytes() {
    // e-acute stored in a latin1 column reaches C as UTF-8 over the utf8mb4 connection
    assertEquals("5", sql("SELECT subject FROM jmush_check WHERE id = 1").length() + "");
    assertEquals(
        List.of("5"), god("think [strlen(sql(SELECT subject FROM jmush_check WHERE id = 1))]"));
  }

  @Test
  void errorsAreMySqlsOwnText() {
    assertEquals(
        List.of("Table '" + DATABASE + ".nosuchtable' doesn't exist", "#-1"),
        god("think [sql(SELECT nothing FROM nosuchtable)]"));
    assertEquals(
        List.of(
            "You have an error in your SQL syntax; check the manual that corresponds to your MySQL"
                + " server version for the right syntax to use near 'SELEC 1' at line 1"),
        god("@sql SELEC 1"));
    assertEquals(
        List.of("Unknown column 'nothing' in 'field list'"),
        god("@sql SELECT nothing FROM jmush_check"));
  }

  @Test
  void touchedRowsAreChangedRowsAsCCountsThem() {
    assertEquals(
        List.of("SQL query touched 1 row."),
        god("@sql UPDATE jmush_check SET note = 'q' WHERE id = 1"));
    // matched but unchanged: mysql_affected_rows is 0, so C says nothing
    assertEquals(List.of(), god("@sql UPDATE jmush_check SET note = 'q' WHERE id = 1"));
    assertEquals(List.of("SQL query touched 3 rows."), god("@sql DELETE FROM jmush_check"));
  }

  @Test
  void sqlTimeoutStopsARunningQuery() {
    long start = System.nanoTime();
    List<String> told =
        god(
            "@sql SELECT COUNT(*) FROM information_schema.columns a, information_schema.columns b,"
                + " information_schema.columns c");
    long millis = (System.nanoTime() - start) / 1_000_000;
    assertTrue(millis < 10_000, "took " + millis + " ms: " + told);
    assertEquals(List.of("Query execution was interrupted"), told);
    assertEquals(List.of("Row 1, Field 1: 1"), god("@sql SELECT 1"));
  }

  @Test
  void aKilledConnectionIsReconnected() {
    List<String> killed = god("@sql KILL CONNECTION_ID()");
    assertEquals(1, killed.size(), killed.toString());
    assertEquals(List.of("Row 1, Field 1: 1"), god("@sql SELECT 1"));
    assertEquals(1, sleeps.get());
  }

  @Test
  void aWrongPasswordFailsToConnect() throws IOException {
    Path file = dir.resolve("bad.conf");
    Files.writeString(
        file,
        "sql_host "
            + env("JMUSH_MYSQL_HOST", "")
            + "\nsql_database "
            + DATABASE
            + "\nsql_username nobody\nsql_password wrong\n");
    Database db = new Database(ConfigLoader.load(file));
    Players.makeMinimal(db);
    Game bad = Game.assemble(db, List.of(new SqlModule(new MariaDbBackend(), millis -> {})));
    assertFalse(SqlConnection.of(bad.database()).connected());
  }
}
