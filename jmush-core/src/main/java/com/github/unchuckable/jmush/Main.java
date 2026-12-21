package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.HelpFiles;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.module.HttpRoute;
import com.github.unchuckable.jmush.module.ModuleLoader;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.HttpListener;
import com.github.unchuckable.jmush.net.RestartState;
import com.github.unchuckable.jmush.net.TextFiles;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import com.github.unchuckable.jmush.relay.Endpoint;
import com.github.unchuckable.jmush.relay.Handshake;
import com.github.unchuckable.jmush.relay.RelayMain;
import com.github.unchuckable.jmush.relay.Supervisor;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.event.Level;

/**
 * Starts a jmush server: {@code Main [netmush.conf]}. The game directory is the config file's
 * directory (text files are read relative to it); without a config file, C's defaults and the
 * working directory. The config's {@code module} lines enable modules ({@link ModuleLoader}). The
 * database is loaded from {@code snapshot_database} ({@link SqliteStore}); without one a new game
 * starts from {@code db_make_minimal}'s world -- Limbo (#0) and Wizard (#1, password {@code
 * potrzebie}). It's dumped there at checkpoints, on {@code @dump} and when the server stops
 * ({@code @shutdown}, or a signal); a server that fails writes a full dump to {@code
 * <snapshot_database>.CRASH} instead. Behind a relay ({@code relay_listen}, {@code
 * relay.RelayMain}), {@code @restart} or a signal leaves the sessions in {@code
 * <snapshot_database>.restart} for the next server and exits with {@link RelayMain#RESTART_STATUS}.
 * It logs through Logback ({@link #configureLogging}): the game directory's {@code logback.xml},
 * else {@code jmush-server-logback.xml}'s rolling {@code logs/jmush.log}.
 */
public final class Main {

  // how long a signal waits for the final dump
  private static final long SHUTDOWN_WAIT_MILLIS = 60_000;

  private Main() {}

  public static void main(String[] args) throws IOException {
    Path configFile = args.length > 0 ? Path.of(args[0]).toAbsolutePath() : null;
    Path gameDirectory = configFile != null ? configFile.getParent() : Path.of("").toAbsolutePath();
    configureLogging(gameDirectory);
    MushConfig config = configFile != null ? ConfigLoader.load(configFile) : MushConfig.defaults();
    Endpoint relayListen = null;
    byte[] relaySecret = null;
    if (!config.relayListen().isEmpty()) {
      relayListen = Endpoint.parse(config.relayListen());
      if (config.relaySecretFile().isEmpty()) {
        throw new IllegalArgumentException("relay_listen needs a relay_secret_file");
      }
      relaySecret = Handshake.readSecret(gameDirectory.resolve(config.relaySecretFile()));
    }
    Database db = new Database(config);
    Path dumpFile = gameDirectory.resolve(config.snapshotDatabase());
    Files.createDirectories(dumpFile.toAbsolutePath().getParent());
    Persistence persistence = new Persistence(db, new SqliteStore(dumpFile));
    if (persistence.load()) {
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("objects", db.top())
          .addKeyValue("file", dumpFile)
          .log("database loaded");
    } else {
      Players.makeMinimal(db);
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("file", dumpFile)
          .log("no database yet, starting a new game");
    }
    Path restartFile = dumpFile.resolveSibling(dumpFile.getFileName() + ".restart");
    Optional<RestartState> restart = Optional.empty();
    try {
      restart = RestartState.take(restartFile);
    } catch (IOException e) {
      GameLog.at(config, LogCategory.PROBLEMS, Level.WARN)
          .setCause(e)
          .log("can't read the restart state: nobody stays logged in");
    }
    restart.ifPresent(state -> state.markConnected(db));
    Game game = Game.assemble(db, ModuleLoader.enabled(config, gameDirectory));
    game.modules().sections().forEach(persistence::attach);
    HelpFiles help = HelpFiles.load(config, gameDirectory);
    help.problems()
        .forEach(
            problem ->
                GameLog.at(config, LogCategory.PROBLEMS, Level.WARN)
                    .addKeyValue("problem", problem)
                    .log("help file"));
    help.attach(db);
    db.setDumps(persistence);
    for (MushConfig.Diagnostic diagnostic : config.diagnostics()) {
      if (diagnostic.kind() != MushConfig.Diagnostic.Kind.NOT_HONORED) {
        GameLog.at(config, LogCategory.STARTUP, Level.WARN)
            .addKeyValue("diagnostic", diagnostic)
            .log("config");
      }
    }
    for (MushModule module : game.modules().installed()) {
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("module", module.name())
          .log("module enabled");
    }
    GameServer server = new GameServer(game.processor(), TextFiles.load(config, gameDirectory));
    restart.ifPresent(server::restore);
    if (relayListen != null) {
      server.bindRelay(new InetSocketAddress(relayListen.host(), relayListen.port()), relaySecret);
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("address", relayListen)
          .log("listening for the relay");
    }
    HttpListener http = null;
    if (!config.httpListen().isEmpty()) {
      Endpoint at = Endpoint.parse(config.httpListen());
      http = HttpListener.start(new InetSocketAddress(at.host(), at.port()), server);
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("address", at.host() + ":" + http.port())
          .log("answering HTTP");
      for (Map.Entry<String, HttpRoute> route : game.modules().httpRoutes().entrySet()) {
        HttpRoute handler = route.getValue();
        http.route(route.getKey(), exchange -> handler.handle(exchange, server));
      }
    } else if (!game.modules().httpRoutes().isEmpty()) {
      GameLog.at(config, LogCategory.STARTUP, Level.WARN)
          .addKeyValue("prefixes", game.modules().httpRoutes().keySet())
          .log("modules' HTTP routes not served: http_listen is empty");
    }
    int port = server.bind(new InetSocketAddress(config.port()));
    GameLog.at(config, LogCategory.SERVER)
        .addKeyValue("mud", config.mudName())
        .addKeyValue("port", port)
        .log("started");
    // a signal stops the loop; the JVM waits here until the final dump is written
    CountDownLatch finished = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.terminate();
                  try {
                    finished.await(SHUTDOWN_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                }));
    if (System.getenv(Supervisor.SUPERVISED) != null) {
      watchSupervisor(server);
    }
    try {
      server.run();
    } catch (IOException | RuntimeException | Error e) {
      try {
        failed(e, server, game, persistence, dumpFile, restartFile);
      } finally {
        finished.countDown();
      }
      throw e;
    } finally {
      if (http != null) {
        http.stop();
      }
    }
    boolean saved;
    Optional<RestartState> handedOver = server.handedOver();
    try {
      GameLog.at(config, LogCategory.SERVER).addKeyValue("file", dumpFile).log("shutting down");
      saved = persistence.dump();
      // even if that dump failed: @restart made one a moment ago
      if (handedOver.isPresent()) {
        handedOver.get().write(restartFile);
      }
    } finally {
      // before System.exit, whose shutdown hook waits for it
      finished.countDown();
    }
    if (handedOver.isPresent()) {
      System.exit(RelayMain.RESTART_STATUS);
    }
    if (!saved) {
      System.exit(1);
    }
  }

  /**
   * Under a {@link Supervisor}, the end of standard input is its signal: the server goes as on
   * SIGTERM (see {@link GameServer#terminate}).
   */
  private static void watchSupervisor(GameServer server) {
    Thread watch =
        new Thread(
            () -> {
              try {
                while (System.in.read() >= 0) {
                  // nothing is said on it
                }
              } catch (IOException e) {
                // the same: the supervisor is gone
              }
              server.terminate();
            },
            "supervisor-watch");
    watch.setDaemon(true);
    watch.start();
  }

  /**
   * C's {@code report()} and crash dump after {@code e}: the sessions go to the next server first
   * (if the server handed them over), since they matter most; then the log entry with the last
   * command started; then the state as it was, in {@code <file>.CRASH}, for looking at -- the next
   * start loads the last checkpoint, never this. What fails here is added to {@code e}.
   */
  private static void failed(
      Throwable e,
      GameServer server,
      Game game,
      Persistence persistence,
      Path dumpFile,
      Path restartFile) {
    MushConfig config = game.processor().database().config();
    boolean restarting = false;
    if (server.crashed() && server.handedOver().isPresent()) {
      try {
        server.handedOver().get().write(restartFile);
        restarting = true;
      } catch (IOException | RuntimeException problem) {
        e.addSuppressed(problem);
      }
    }
    Path crash = dumpFile.resolveSibling(dumpFile.getFileName() + ".CRASH");
    GameLog.at(config, LogCategory.SERVER, Level.ERROR)
        .addKeyValue("file", crash)
        .addKeyValue("command", game.processor().lastCommand())
        .addKeyValue("restarting", restarting)
        .setCause(e)
        .log("server failed, writing a crash dump");
    try {
      persistence.dumpAll(new SqliteStore(crash));
    } catch (RuntimeException problem) {
      e.addSuppressed(problem);
    }
  }

  /**
   * Points Logback at its configuration before anything logs: an explicit {@code
   * -Dlogback.configurationFile} stays; else the game directory's {@code logback.xml}, else the
   * bundled {@code jmush-server-logback.xml}. {@code ${jmush.game}} is the game directory there.
   */
  static void configureLogging(Path gameDirectory) {
    System.setProperty("jmush.game", gameDirectory.toString());
    if (System.getProperty("logback.configurationFile") == null) {
      Path own = gameDirectory.resolve("logback.xml");
      System.setProperty(
          "logback.configurationFile",
          Files.isRegularFile(own) ? own.toString() : "jmush-server-logback.xml");
    }
  }
}
