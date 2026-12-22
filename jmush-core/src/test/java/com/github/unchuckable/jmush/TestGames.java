package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** What most tests of commands need: a config, objects, a processor, and what players were told. */
public final class TestGames {

  private TestGames() {}

  /** The config of a {@code netmush.conf} with {@code conf} in it, written to {@code dir}. */
  public static MushConfig config(Path dir, String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    return ConfigLoader.load(file);
  }

  /** An object with the given number, name, type and owner, in no database yet. */
  public static MushObject object(int dbref, String name, ObjectType type, int owner) {
    return new MushObject()
        .setDbRef(DbRef.of(dbref))
        .setName(name)
        .setType(type)
        .setOwner(DbRef.of(owner));
  }

  /** A new player in {@code db}'s starting room (password {@code secret}), not connected. */
  public static MushObject player(Database db, String name) {
    MushObject player = Players.create(db, name, "secret", false, m -> {});
    Locations.move(db, player, Players.startRoom(db));
    return player;
  }

  /** The built-in commands and functions over {@code db}, without its config's aliases. */
  public static CommandProcessor processor(Database db) {
    return new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
  }

  /** What {@code who} was told during {@code ctx}'s command. */
  public static List<String> told(ExecutionContext ctx, MushObject who) {
    return told(List.of(ctx), who);
  }

  /** What {@code who} was told during the commands of {@code contexts}, in order. */
  public static List<String> told(List<ExecutionContext> contexts, MushObject who) {
    List<String> lines = new ArrayList<>();
    for (ExecutionContext ctx : contexts) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(who.getDbRef())) {
          lines.add(n.message());
        }
      }
    }
    return lines;
  }
}
