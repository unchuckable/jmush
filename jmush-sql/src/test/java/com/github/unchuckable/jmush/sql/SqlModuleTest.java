package com.github.unchuckable.jmush.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The module over an in-memory H2 database (MySQL mode) standing in for the SQL server. */
class SqlModuleTest {

  @TempDir Path dir;

  private final H2Backend backend = new H2Backend();
  private final AtomicInteger sleeps = new AtomicInteger();
  private static final AtomicInteger DATABASES = new AtomicInteger();

  private Game game(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    Database db = new Database(config);
    Players.makeMinimal(db);
    return Game.assemble(db, List.of(new SqlModule(backend, millis -> sleeps.incrementAndGet())));
  }

  /** A game connected to a fresh database holding a small table. */
  private Game connected(String extraConf) throws IOException {
    Game game = game("sql_database test" + DATABASES.incrementAndGet() + "\n" + extraConf);
    assertTrue(SqlConnection.of(game.database()).connected());
    god(game, "@sql CREATE TABLE t (id INT, name VARCHAR(20), note VARCHAR(20))");
    god(game, "@sql INSERT INTO t VALUES (1, 'alpha', 'x'), (2, 'beta', NULL), (3, '', 'z')");
    return game;
  }

  private Game connected() throws IOException {
    return connected("");
  }

  private static MushObject god(Game game) {
    return game.database().get(Database.GOD);
  }

  private static List<String> god(Game game, String line) {
    return type(game, god(game), line);
  }

  private static MushObject player(Game game, String name) {
    Database db = game.database();
    MushObject p = Players.create(db, name, "secret", false, m -> {});
    Locations.move(db, p, Players.startRoom(db));
    p.addFlag(Flag.CONNECTED);
    return p;
  }

  /** What {@code who} was told when typing {@code line}. */
  private static List<String> type(Game game, MushObject who, String line) {
    ExecutionContext ctx = game.processor().typed(who, line);
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(who.getDbRef())) {
        lines.add(n.message());
      }
    }
    return lines;
  }

  private static List<String> think(Game game, MushObject who, String expression) {
    return type(game, who, "think " + expression);
  }

  @Test
  void sqlJoinsRowsAndFieldsWithItsDelimiters() throws IOException {
    Game game = connected();
    MushObject god = god(game);
    assertEquals(
        List.of("1 alpha x 2 beta  3  z"), think(game, god, "[sql(SELECT * FROM t ORDER BY id)]"));
    assertEquals(
        List.of("1:alpha:x|2:beta:|3::z"),
        think(game, god, "[sql(SELECT * FROM t ORDER BY id,|,:)]"));
    assertEquals(
        List.of("1alphax2beta3z"), think(game, god, "[sql(SELECT * FROM t ORDER BY id,@@)]"));
    assertEquals(
        List.of("1 alpha\r\n2 beta\r\n3 "),
        think(game, god, "[sql(SELECT id\\, name FROM t ORDER BY id,%r,)]"));
    assertEquals(List.of("[]"), think(game, god, "\\[[sql(SELECT * FROM t WHERE id > 9)]\\]"));
    assertEquals(List.of("[]"), think(game, god, "\\[[sql(,|)]\\]"));
    assertEquals(
        List.of("#-1 FUNCTION (SQL) EXPECTS BETWEEN 1 AND 3 ARGUMENTS"),
        think(game, god, "[sql()]"));
  }

  @Test
  void delimitersAreCheckedBeforeTheQueryRuns() throws IOException {
    Game game = connected();
    MushObject god = god(game);
    assertEquals(
        List.of("#-1 SEPARATOR MUST BE ONE CHARACTER"),
        think(game, god, "[sql(DELETE FROM t,ab)]"));
    assertEquals(
        List.of("#-1 SEPARATOR MUST BE ONE CHARACTER"),
        think(game, god, "[sql(DELETE FROM t,|,ab)]"));
    assertEquals(List.of("3"), think(game, god, "[sql(SELECT COUNT\\(*\\) FROM t)]"));
    assertEquals(
        List.of("#-1 FUNCTION (SQL) EXPECTS BETWEEN 1 AND 3 ARGUMENTS"),
        think(game, god, "[sql(a,b,c,d)]"));
  }

  @Test
  void atSqlTellsEachFieldAndNullAsNull() throws IOException {
    Game game = connected();
    assertEquals(
        List.of(
            "Row 1, Field 1: 2",
            "Row 1, Field 2: beta",
            "Row 1, Field 3: NULL",
            "Row 2, Field 1: 3",
            "Row 2, Field 2: NULL",
            "Row 2, Field 3: z"),
        god(game, "@sql SELECT * FROM t WHERE id > 1 ORDER BY id"));
  }

  @Test
  void changesReportTheRowsTheyTouched() throws IOException {
    Game game = connected();
    assertEquals(List.of("SQL query touched 1 row."), god(game, "@sql DELETE FROM t WHERE id = 1"));
    assertEquals(List.of("SQL query touched 2 rows."), god(game, "@sql UPDATE t SET note = 'q'"));
    assertEquals(List.of(), god(game, "@sql UPDATE t SET note = 'q' WHERE id = 9"));
    // and the function returns nothing for them
    assertEquals(
        List.of("SQL query touched 1 row.", "[]"),
        think(game, god(game), "\\[[sql(DELETE FROM t WHERE id = 2)]\\]"));
  }

  @Test
  void errorsTellThePlayerAndReturnMinusOne() throws IOException {
    Game game = connected();
    List<String> told = think(game, god(game), "[sql(SELECT nothing FROM nowhere)]");
    assertEquals(2, told.size());
    assertTrue(told.get(0).contains("NOWHERE"), told.get(0));
    assertEquals("#-1", told.get(1));
  }

  @Test
  void godAndUseSqlMayQueryButNotWizards() throws IOException {
    Game game = connected();
    MushObject wizard = player(game, "Wiz");
    wizard.addFlag(Flag.WIZARD);
    MushObject trusted = player(game, "Trusted");
    trusted.addPower(Power.USE_SQL);
    MushObject mortal = player(game, "Mortal");
    assertEquals(List.of("#-1 PERMISSION DENIED"), think(game, wizard, "[sql(SELECT 1)]"));
    assertEquals(List.of("#-1 PERMISSION DENIED"), think(game, mortal, "[sql(SELECT 1)]"));
    assertEquals(List.of("1"), think(game, trusted, "[sql(SELECT 1)]"));
    assertEquals(List.of("Row 1, Field 1: 1"), type(game, trusted, "@sql SELECT 1"));
    assertEquals(List.of("Permission denied."), type(game, wizard, "@sql SELECT 1"));
    assertEquals(List.of("Permission denied."), type(game, trusted, "@sqldisconnect"));
    assertTrue(SqlConnection.of(game.database()).connected());
    // the bits are where function_access would change them
    assertEquals(Integer.valueOf(CommandAccess.SQL_OK), game.functions().permissions("sql", 0));
  }

  @Test
  void withoutADatabaseThereIsNoConnection() throws IOException {
    Game game = game("");
    assertFalse(SqlConnection.of(game.database()).connected());
    assertEquals(0, backend.attempts);
    assertEquals(
        List.of("No SQL database connection.", "#-1"), think(game, god(game), "[sql(SELECT 1)]"));
    assertEquals(List.of("No SQL database connection."), god(game, "@sql SELECT 1"));
    assertEquals(List.of("Database connection attempt failed."), god(game, "@sqlconnect"));
    assertEquals(0, sleeps.get());
  }

  @Test
  void sqlReconnectDoesntWaitForAConnectionThatCantBeMade() throws IOException {
    // C sleeps three seconds per query here, though sql_init returns at once
    Game game = game("sql_reconnect 1\n");
    assertEquals(
        List.of("No SQL database connection.", "#-1"), think(game, god(game), "[sql(SELECT 1)]"));
    assertEquals(0, sleeps.get());
    assertEquals(0, backend.attempts);
  }

  @Test
  void sqlReconnectTriesThreeTimesASecondApart() throws IOException {
    backend.down = true;
    Game game = game("sql_database down\nsql_reconnect 1\n");
    assertEquals(1, backend.attempts);
    assertEquals(List.of("No SQL database connection."), god(game, "@sql SELECT 1"));
    assertEquals(1 + SqlConnection.RETRY_TIMES, backend.attempts);
    assertEquals(SqlConnection.RETRY_TIMES, sleeps.get());
    backend.down = false;
    assertEquals(List.of("Row 1, Field 1: 1"), god(game, "@sql SELECT 1"));
    assertEquals(SqlConnection.RETRY_TIMES + 1, sleeps.get());
  }

  @Test
  void withoutSqlReconnectALostConnectionStaysLost() throws IOException {
    backend.down = true;
    Game game = game("sql_database down2\n");
    assertEquals(List.of("No SQL database connection."), god(game, "@sql SELECT 1"));
    assertEquals(1, backend.attempts);
    assertEquals(0, sleeps.get());
  }

  @Test
  void connectAndDisconnect() throws Exception {
    Game game = connected();
    assertEquals(List.of(), god(game, "@sqldisconnect"));
    assertFalse(SqlConnection.of(game.database()).connected());
    assertEquals(List.of("No SQL database connection."), god(game, "@sql SELECT 1"));
    assertEquals(List.of("Database connection succeeded."), god(game, "@sqlconnect"));
    assertEquals(List.of("Row 1, Field 1: 3"), god(game, "@sql SELECT COUNT(*) FROM t"));
    // connecting again replaces the connection
    assertEquals(List.of("Database connection succeeded."), god(game, "@sqlconnect"));
    assertTrue(backend.connections.get(backend.connections.size() - 2).isClosed());
  }

  @Test
  void aServerThatWentAwayIsReconnectedAndTheQueryRetried() throws Exception {
    Game game = connected();
    backend.kill();
    assertEquals(List.of("Row 1, Field 1: 3"), god(game, "@sql SELECT COUNT(*) FROM t"));
    assertEquals(1, sleeps.get());
    backend.kill();
    backend.down = true;
    List<String> told = god(game, "@sql SELECT COUNT(*) FROM t");
    assertEquals(1, told.size());
    assertFalse(told.get(0).startsWith("Row"), told.get(0));
    assertEquals(1 + SqlConnection.RETRY_TIMES, sleeps.get());
    assertFalse(SqlConnection.of(game.database()).connected());
  }

  @Test
  void sqlTimeoutCancelsALongQuery() throws IOException {
    Game game = connected("sql_timeout 1\n");
    long start = System.nanoTime();
    List<String> told =
        god(
            game,
            "@sql WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n <"
                + " 1000000000) SELECT COUNT(*) FROM r");
    long seconds = (System.nanoTime() - start) / 1_000_000_000L;
    assertTrue(seconds < 30, "took " + seconds + " s");
    assertEquals(1, told.size());
    assertFalse(told.get(0).startsWith("Row"), told.get(0));
    // the connection still works
    assertEquals(List.of("3"), think(game, god(game), "[sql(SELECT COUNT\\(*\\) FROM t)]"));
  }

  @Test
  void textGoesToTheServerAsItsUtf8Bytes() {
    // the game's bytes C3 A9 are UTF-8 for e-acute, which the server sees as one character
    String bytes = new String(new byte[] {(byte) 0xC3, (byte) 0xA9}, StandardCharsets.ISO_8859_1);
    String eAcute = String.valueOf((char) 0xE9);
    assertEquals(eAcute, SqlConnection.toServer(bytes, StandardCharsets.ISO_8859_1));
    assertEquals(bytes, SqlConnection.fromServer(eAcute, StandardCharsets.ISO_8859_1));
    assertEquals(eAcute, SqlConnection.toServer(eAcute, StandardCharsets.UTF_8));
  }
}
