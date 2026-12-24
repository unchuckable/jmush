package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.persist.SectionHandler;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One game's installed modules: what they registered, in the order the config enabled them -- which
 * is the order their hooks run. The hooks are arrays, so a game without modules pays an empty loop
 * where they're called.
 */
public final class Modules {

  /** No modules. */
  public static final Modules NONE =
      new Modules(
          List.of(),
          List.of(),
          List.of(),
          new LineHandler[0],
          new ConnectionListener[0],
          new PlayerListener[0],
          new ObjectListener[0],
          new DumpListener[0],
          Map.of(),
          Map.of(),
          Map.of());

  private final List<MushModule> installed;
  private final List<CommandEntry> commands;
  private final List<Class<?>> functionProviders;
  private final LineHandler[] lineHandlers;
  private final ConnectionListener[] connectionListeners;
  private final PlayerListener[] playerListeners;
  private final ObjectListener[] objectListeners;
  private final DumpListener[] dumpListeners;
  private final Map<String, SectionHandler> sections;
  private final Map<String, HttpRoute> httpRoutes;

  private final Map<String, ScriptLanguage> scriptLanguages;

  private Modules(
      List<MushModule> installed,
      List<CommandEntry> commands,
      List<Class<?>> functionProviders,
      LineHandler[] lineHandlers,
      ConnectionListener[] connectionListeners,
      PlayerListener[] playerListeners,
      ObjectListener[] objectListeners,
      DumpListener[] dumpListeners,
      Map<String, SectionHandler> sections,
      Map<String, HttpRoute> httpRoutes,
      Map<String, ScriptLanguage> scriptLanguages) {
    this.scriptLanguages = scriptLanguages;
    this.sections = sections;
    this.httpRoutes = httpRoutes;
    this.installed = installed;
    this.commands = commands;
    this.functionProviders = functionProviders;
    this.lineHandlers = lineHandlers;
    this.connectionListeners = connectionListeners;
    this.playerListeners = playerListeners;
    this.objectListeners = objectListeners;
    this.dumpListeners = dumpListeners;
  }

  /**
   * Installs {@code modules} into one game, in order. A module whose installation throws is
   * reported on the config ({@code MODULE_PROBLEM}) and left out: the commands, functions and hooks
   * it had registered are dropped, but state it put on the database and settings it claimed stay.
   */
  public static Modules install(MushConfig config, Database db, List<MushModule> modules) {
    List<MushModule> installed = new ArrayList<>();
    List<CommandEntry> commands = new ArrayList<>();
    List<Class<?>> providers = new ArrayList<>();
    List<LineHandler> lines = new ArrayList<>();
    List<ConnectionListener> connections = new ArrayList<>();
    List<PlayerListener> players = new ArrayList<>();
    List<ObjectListener> objects = new ArrayList<>();
    List<DumpListener> dumps = new ArrayList<>();
    Map<String, SectionHandler> sections = new LinkedHashMap<>();
    Map<String, HttpRoute> routes = new LinkedHashMap<>();
    Map<String, ScriptLanguage> languages = new LinkedHashMap<>();
    for (MushModule module : modules) {
      ModuleContext context = new ModuleContext(module, config, db);
      try {
        module.install(context);
      } catch (RuntimeException e) {
        ModuleLoader.problem(config, module.name(), module.name() + ": installation failed: " + e);
        continue;
      }
      installed.add(module);
      commands.addAll(context.commands);
      providers.addAll(context.functionProviders);
      lines.addAll(context.lineHandlers);
      connections.addAll(context.connectionListeners);
      players.addAll(context.playerListeners);
      objects.addAll(context.objectListeners);
      dumps.addAll(context.dumpListeners);
      if (context.section != null) {
        sections.put(module.name(), context.section);
      }
      context.scriptLanguages.forEach(l -> languages.putIfAbsent(l.name(), l));
      context.httpRoutes.forEach(
          (prefix, route) -> {
            if (routes.putIfAbsent(prefix, route) != null) {
              ModuleLoader.problem(
                  config,
                  module.name(),
                  module.name() + ": HTTP prefix " + prefix + " already taken");
            }
          });
    }
    return new Modules(
        List.copyOf(installed),
        List.copyOf(commands),
        List.copyOf(providers),
        lines.toArray(new LineHandler[0]),
        connections.toArray(new ConnectionListener[0]),
        players.toArray(new PlayerListener[0]),
        objects.toArray(new ObjectListener[0]),
        dumps.toArray(new DumpListener[0]),
        Collections.unmodifiableMap(sections),
        Collections.unmodifiableMap(routes),
        Collections.unmodifiableMap(languages));
  }

  /** The {@code @script} language called {@code name}, or {@code null}. */
  public ScriptLanguage scriptLanguage(String name) {
    return scriptLanguages.get(name);
  }

  /** The modules' HTTP routes by path prefix ({@code ModuleContext.http}). */
  public Map<String, HttpRoute> httpRoutes() {
    return httpRoutes;
  }

  /** The modules' saved state, by module name ({@code ModuleContext.persistent}), in hook order. */
  public Map<String, SectionHandler> sections() {
    return sections;
  }

  /** The game's modules, kept on its database by its command processor; {@link #NONE} if none. */
  public static Modules of(Database db) {
    Modules modules = db.extension(Modules.class);
    return modules != null ? modules : NONE;
  }

  /** The installed modules, in hook order. */
  public List<MushModule> installed() {
    return installed;
  }

  /** The modules' commands, for the command table. */
  public List<CommandEntry> commands() {
    return commands;
  }

  /** The modules' function provider classes, for the function registry. */
  public List<Class<?>> functionProviders() {
    return functionProviders;
  }

  /** Offers {@code line} to each line handler in turn: whether one took it. */
  public boolean handleLine(ExecutionContext ctx, String line) {
    for (LineHandler handler : lineHandlers) {
      if (handler.handle(ctx, line)) {
        return true;
      }
    }
    return false;
  }

  public void connected(ExecutionContext ctx, MushObject player) {
    for (ConnectionListener listener : connectionListeners) {
      listener.connected(ctx, player);
    }
  }

  public void disconnected(ExecutionContext ctx, MushObject player) {
    for (ConnectionListener listener : connectionListeners) {
      listener.disconnected(ctx, player);
    }
  }

  public void loggedIn(ExecutionContext ctx, MushObject player) {
    for (ConnectionListener listener : connectionListeners) {
      listener.loggedIn(ctx, player);
    }
  }

  public void disconnecting(ExecutionContext ctx, MushObject player) {
    for (ConnectionListener listener : connectionListeners) {
      listener.disconnecting(ctx, player);
    }
  }

  public void beforeDump(ExecutionContext ctx) {
    for (DumpListener listener : dumpListeners) {
      listener.beforeDump(ctx);
    }
  }

  public void playerCreated(ExecutionContext ctx, MushObject player, boolean guest) {
    for (PlayerListener listener : playerListeners) {
      listener.created(ctx, player, guest);
    }
  }

  public void objectDestroyed(ExecutionContext ctx, MushObject object) {
    for (ObjectListener listener : objectListeners) {
      listener.destroyed(ctx, object);
    }
  }

  public void playerDestroyed(ExecutionContext ctx, MushObject victim, MushObject heir) {
    for (ObjectListener listener : objectListeners) {
      listener.playerDestroyed(ctx, victim, heir);
    }
  }
}
