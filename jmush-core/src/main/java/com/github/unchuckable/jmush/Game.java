package com.github.unchuckable.jmush;

import com.github.unchuckable.jmush.command.AccessDirectives;
import com.github.unchuckable.jmush.command.AdminCommands;
import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One game's parts, put together the same way for a server and for tests: its modules installed
 * into the database, their functions in the registry (before the config's function aliases are
 * resolved, so an alias may name one) and their commands in the command table after the built-ins.
 */
public record Game(
    MushConfig config,
    Database database,
    Modules modules,
    FunctionRegistry functions,
    MushcodeParser parser,
    CommandProcessor processor) {

  /** Assembles a game on {@code db} (with {@code db.config()}) with {@code modules} installed. */
  public static Game assemble(Database db, List<MushModule> modules) {
    MushConfig config = db.config();
    AdminCommands.applyConfigAccess(db);
    Modules installed = Modules.install(config, db, modules);
    List<Class<?>> providers = new ArrayList<>(BuiltinFunctions.providers());
    providers.addAll(BuiltinCommands.functionProviders());
    providers.addAll(installed.functionProviders());
    FunctionRegistry registry = FunctionRegistry.build(providers).forConfig(config);
    registry
        .declaredPermissions()
        .forEach(
            (name, perms) ->
                registry.setPermissions(
                    name,
                    perms,
                    ctx -> CommandAccess.check(ctx.database(), ctx.getExecutor(), perms)));
    MushcodeParser parser = new MushcodeParser(registry, config);
    List<CommandEntry> commands = new ArrayList<>(BuiltinCommands.all());
    Set<String> builtin = new HashSet<>();
    for (CommandEntry entry : commands) {
      builtin.add(entry.name());
    }
    for (CommandEntry entry : installed.commands()) {
      if (builtin.contains(entry.name())) {
        config.report(
            MushConfig.Diagnostic.builder()
                .kind(MushConfig.Diagnostic.Kind.MODULE_PROBLEM)
                .directive("module")
                .detail("command " + entry.name() + " is a built-in's name (the built-in wins)")
                .build());
      }
      commands.add(entry);
    }
    CommandProcessor processor =
        new CommandProcessor(CommandTable.of(commands, config), parser, db, installed);
    AccessDirectives.applyAll(db, parser, processor.table());
    return new Game(config, db, installed, registry, parser, processor);
  }
}
