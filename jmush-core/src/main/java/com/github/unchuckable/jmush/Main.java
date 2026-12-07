package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.HelpFiles;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.module.ModuleLoader;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.TextFiles;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Starts a jmush server: {@code Main [netmush.conf]}. The game directory is the config file's
 * directory (text files are read relative to it); without a config file, C's defaults and the
 * working directory. The config's {@code module} lines enable modules ({@link ModuleLoader}). The
 * database is loaded from {@code snapshot_database} ({@link SqliteStore}); without one a new game
 * starts from {@code db_make_minimal}'s world -- Limbo (#0) and Wizard (#1, password {@code
 * potrzebie}). It's dumped there at checkpoints, on {@code @dump} and when the server stops
 * ({@code @shutdown}, or a signal); a server that fails writes a full dump to {@code
 * <snapshot_database>.CRASH} instead.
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
    int port = server.bind(new InetSocketAddress(config.port()));
    System.err.println("jmush: " + config.mudName() + " listening on port " + port);
    // a signal stops the loop; the JVM waits here until the final dump is written
    Thread main = Thread.currentThread();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.shutdown();
                  try {
                    main.join(SHUTDOWN_WAIT_MILLIS);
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
      throw e;
    }
    System.err.println("jmush: shutting down, dumping to " + dumpFile);
    if (!persistence.dump()) {
      System.exit(1);
    }
  }
}
