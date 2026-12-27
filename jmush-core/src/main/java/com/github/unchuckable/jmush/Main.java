package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.HelpFiles;
import com.github.unchuckable.jmush.command.HelpSupplements;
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

  private final MushConfig config;
  private final Path gameDirectory;
  private final RelayListen relayListen;
  private final Database db;
  private final Path dumpFile;
  private final Path restartFile;
  private final Persistence persistence;
  private final Game game;
  private final GameServer server;

  /** What the server before this one handed over; its file is gone (see {@link #putBack}). */
  private final Optional<RestartState> restart;

  /** {@code http_listen}'s, once it listens. */
  private HttpListener http;

  /** Counted down when nothing is left to write: the JVM may go. */
  private final CountDownLatch finished = new CountDownLatch(1);

  /** {@code relay_listen}, and the secret shared with the relay. */
  private record RelayListen(Endpoint address, byte[] secret) {

    /** {@code null} if the config asks for no relay. */
    static RelayListen of(MushConfig config, Path gameDirectory) throws IOException {
      if (config.relayListen().isEmpty()) {
        return null;
      }
      Endpoint address = Endpoint.parse(config.relayListen());
      if (config.relaySecretFile().isEmpty()) {
        throw new IllegalArgumentException("relay_listen needs a relay_secret_file");
      }
      return new RelayListen(
          address, Handshake.readSecret(gameDirectory.resolve(config.relaySecretFile())));
    }
  }

  public static void main(String[] args) throws IOException {
    Path configFile = args.length > 0 ? Path.of(args[0]).toAbsolutePath() : null;
    Path gameDirectory = configFile != null ? configFile.getParent() : Path.of("").toAbsolutePath();
    configureLogging(gameDirectory);
    MushConfig config = configFile != null ? ConfigLoader.load(configFile) : MushConfig.defaults();
    int status = new Main(config, gameDirectory).serve();
    if (status != 0) {
      System.exit(status);
    }
  }

  /** Loads the game, and what the server before this one handed over; nothing listens yet. */
  private Main(MushConfig config, Path gameDirectory) throws IOException {
    this.config = config;
    this.gameDirectory = gameDirectory;
    relayListen = RelayListen.of(config, gameDirectory);
    db = new Database(config);
    dumpFile = gameDirectory.resolve(config.snapshotDatabase());
    restartFile = dumpFile.resolveSibling(dumpFile.getFileName() + ".restart");
    Files.createDirectories(dumpFile.toAbsolutePath().getParent());
    persistence = new Persistence(db, new SqliteStore(dumpFile));
    loadDatabase();
    restart = takeRestartState();
    // before the modules load their state, so they see who is there
    restart.ifPresent(state -> state.markConnected(db));
    try {
      game = Game.assemble(db, ModuleLoader.enabled(config, gameDirectory));
      game.modules().sections().forEach(persistence::attach);
      loadHelp();
      db.setDumps(persistence);
      logSetup();
      server = new GameServer(game.processor(), TextFiles.load(config, gameDirectory));
      for (MushModule module : game.modules().installed()) {
        module.starting(game);
      }
    } catch (RuntimeException | Error e) {
      putBack(e);
      throw e;
    }
    // not put back if this fails: the state itself could be why, and no server would ever start
    restart.ifPresent(server::restore);
  }

  private void loadDatabase() throws IOException {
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
  }

  private Optional<RestartState> takeRestartState() {
    try {
      return RestartState.take(restartFile);
    } catch (IOException e) {
      GameLog.at(config, LogCategory.PROBLEMS, Level.WARN)
          .setCause(e)
          .log("can't read the restart state: nobody stays logged in");
      return Optional.empty();
    }
  }

  /**
   * This server can't start, because of {@code e}: the sessions it would have continued are for the
   * next one to find. What fails here is added to {@code e}.
   */
  private void putBack(Throwable e) {
    if (restart.isPresent()) {
      try {
        restart.get().write(restartFile);
      } catch (IOException | RuntimeException problem) {
        e.addSuppressed(problem);
      }
    }
  }

  private void loadHelp() {
    HelpFiles help =
        HelpFiles.load(config, gameDirectory, HelpSupplements.of(config, game.modules()));
    for (String problem : help.problems()) {
      GameLog.at(config, LogCategory.PROBLEMS, Level.WARN)
          .addKeyValue("problem", problem)
          .log("help file");
    }
    help.attach(db);
  }

  /** The config's problems and the modules, once both are complete. */
  private void logSetup() {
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
  }

  /** Runs the server to its end and saves the game; returns the exit status. */
  private int serve() throws IOException {
    try {
      try {
        listen();
      } catch (IOException | RuntimeException | Error e) {
        putBack(e);
        throw e;
      }
      terminateOnSignals();
      run();
    } finally {
      // its threads would keep the JVM alive, also if a port couldn't be had
      if (http != null) {
        http.stop();
      }
    }
    return save();
  }

  private void listen() throws IOException {
    if (relayListen != null) {
      Endpoint at = relayListen.address();
      server.bindRelay(new InetSocketAddress(at.host(), at.port()), relayListen.secret());
      GameLog.at(config, LogCategory.STARTUP)
          .addKeyValue("address", at)
          .log("listening for the relay");
    }
    listenHttp();
    int port = server.bind(new InetSocketAddress(config.port()));
    GameLog.at(config, LogCategory.SERVER)
        .addKeyValue("mud", config.mudName())
        .addKeyValue("port", port)
        .log("started");
  }

  private void listenHttp() throws IOException {
    Map<String, HttpRoute> routes = game.modules().httpRoutes();
    if (config.httpListen().isEmpty()) {
      if (!routes.isEmpty()) {
        GameLog.at(config, LogCategory.STARTUP, Level.WARN)
            .addKeyValue("prefixes", routes.keySet())
            .log("modules' HTTP routes not served: http_listen is empty");
      }
      return;
    }
    Endpoint at = Endpoint.parse(config.httpListen());
    http = HttpListener.start(new InetSocketAddress(at.host(), at.port()), server);
    GameLog.at(config, LogCategory.STARTUP)
        .addKeyValue("address", at.host() + ":" + http.port())
        .log("answering HTTP");
    routes.forEach(
        (prefix, route) -> http.route(prefix, exchange -> route.handle(exchange, server)));
  }

  /** A signal stops the loop; the JVM waits until the final dump is written. */
  private void terminateOnSignals() {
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
      watchSupervisor();
    }
  }

  /** The game loop; if it fails, what can be kept is written before the failure goes on. */
  private void run() throws IOException {
    try {
      server.run();
    } catch (IOException | RuntimeException | Error e) {
      try {
        failed(e);
      } finally {
        finished.countDown();
      }
      throw e;
    }
  }

  /** The final dump and, for {@code @restart}, the sessions; returns the exit status. */
  private int save() throws IOException {
    try {
      GameLog.at(config, LogCategory.SERVER).addKeyValue("file", dumpFile).log("shutting down");
      boolean saved = persistence.dump();
      Optional<RestartState> handedOver = server.handedOver();
      // even if that dump failed: @restart made one a moment ago
      if (handedOver.isPresent()) {
        handedOver.get().write(restartFile);
        return RelayMain.RESTART_STATUS;
      }
      return saved ? 0 : 1;
    } finally {
      // before System.exit, whose shutdown hook waits for it
      finished.countDown();
    }
  }

  /**
   * Under a {@link Supervisor}, the end of standard input is its signal: the server goes as on
   * SIGTERM (see {@link GameServer#terminate}).
   */
  private void watchSupervisor() {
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
  private void failed(Throwable e) {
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
