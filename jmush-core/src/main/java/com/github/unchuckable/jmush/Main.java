package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.HelpFiles;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.module.ModuleLoader;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.RestartState;
import com.github.unchuckable.jmush.net.TextFiles;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import com.github.unchuckable.jmush.relay.Endpoint;
import com.github.unchuckable.jmush.relay.Handshake;
import com.github.unchuckable.jmush.relay.RelayMain;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
 */
public final class Main {

  // how long a signal waits for the final dump
  private static final long SHUTDOWN_WAIT_MILLIS = 60_000;

  private Main() {}

  public static void main(String[] args) throws IOException {
    MushConfig config;
    Path gameDirectory;
    if (args.length > 0) {
      Path file = Path.of(args[0]).toAbsolutePath();
      config = ConfigLoader.load(file);
      gameDirectory = file.getParent();
    } else {
      config = MushConfig.defaults();
      gameDirectory = Path.of("").toAbsolutePath();
    }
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
      System.err.println("jmush: loaded " + db.top() + " objects from " + dumpFile);
    } else {
      Players.makeMinimal(db);
      System.err.println("jmush: no " + dumpFile + " yet, starting a new game");
    }
    Path restartFile = dumpFile.resolveSibling(dumpFile.getFileName() + ".restart");
    Optional<RestartState> restart = Optional.empty();
    try {
      restart = RestartState.take(restartFile);
    } catch (IOException e) {
      System.err.println("jmush: nobody stays logged in: " + e);
    }
    restart.ifPresent(state -> state.markConnected(db));
    Game game = Game.assemble(db, ModuleLoader.enabled(config, gameDirectory));
    game.modules().sections().forEach(persistence::attach);
    HelpFiles help = HelpFiles.load(config, gameDirectory);
    help.problems().forEach(problem -> System.err.println("help: " + problem));
    help.attach(db);
    db.setDumps(persistence);
    for (MushConfig.Diagnostic diagnostic : config.diagnostics()) {
      if (diagnostic.kind() != MushConfig.Diagnostic.Kind.NOT_HONORED) {
        System.err.println("config: " + diagnostic);
      }
    }
    for (MushModule module : game.modules().installed()) {
      System.err.println("jmush: module " + module.name() + " enabled");
    }
    GameServer server = new GameServer(game.processor(), TextFiles.load(config, gameDirectory));
    restart.ifPresent(server::restore);
    if (relayListen != null) {
      server.bindRelay(new InetSocketAddress(relayListen.host(), relayListen.port()), relaySecret);
      System.err.println("jmush: listening for the relay on " + relayListen);
    }
    int port = server.bind(new InetSocketAddress(config.port()));
    System.err.println("jmush: " + config.mudName() + " listening on port " + port);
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
    try {
      server.run();
    } catch (IOException | RuntimeException | Error e) {
      Path crash = dumpFile.resolveSibling(dumpFile.getFileName() + ".CRASH");
      System.err.println("jmush: server failed, writing " + crash + ": " + e);
      persistence.dumpAll(new SqliteStore(crash));
      finished.countDown();
      throw e;
    }
    System.err.println("jmush: shutting down, dumping to " + dumpFile);
    boolean saved = persistence.dump();
    if (server.handedOver().isPresent()) {
      // even if that dump failed: @restart made one a moment ago
      server.handedOver().get().write(restartFile);
      finished.countDown();
      System.exit(RelayMain.RESTART_STATUS);
    }
    finished.countDown();
    if (!saved) {
      System.exit(1);
    }
  }
}
