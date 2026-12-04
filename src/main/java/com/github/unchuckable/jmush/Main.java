package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.TextFiles;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;

/**
 * Starts a jmush server: {@code Main [netmush.conf]}. The game directory is the config file's
 * directory (text files are read relative to it); without a config file, C's defaults and the
 * working directory. There's no persistence yet: every start is {@code db_make_minimal}'s world --
 * Limbo (#0) and Wizard (#1, password {@code potrzebie}).
 */
public final class Main {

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
    for (MushConfig.Diagnostic diagnostic : config.diagnostics()) {
      if (diagnostic.kind() != MushConfig.Diagnostic.Kind.NOT_HONORED) {
        System.err.println("config: " + diagnostic);
      }
    }
    Database db = new Database(config);
    Players.makeMinimal(db);
    FunctionRegistry registry =
        FunctionRegistry.build(BuiltinFunctions.providers()).forConfig(config);
    MushcodeParser parser = new MushcodeParser(registry, config);
    CommandProcessor processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all(), config), parser, db);
    GameServer server = new GameServer(processor, TextFiles.load(config, gameDirectory));
    int port = server.bind(new InetSocketAddress(config.port()));
    System.err.println("jmush: " + config.mudName() + " listening on port " + port);
    Runtime.getRuntime().addShutdownHook(new Thread(server::shutdown));
    server.run();
  }
}
