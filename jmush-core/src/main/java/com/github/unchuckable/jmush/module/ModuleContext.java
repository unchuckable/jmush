package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.command.CommandScanner;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.persist.SectionHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a module's {@link MushModule#install} works with: the game's configuration and database, and
 * the registration of what the module adds. Commands join the built-in command table (a built-in of
 * the same name wins, and the clash is reported on the config); function providers are classes like
 * {@code functions.builtin}'s, with {@code @MushFunction} methods (a duplicate name fails the
 * game's start).
 */
public final class ModuleContext {

  private final MushModule module;
  private final MushConfig config;
  private final Database database;
  final List<CommandEntry> commands = new ArrayList<>();
  final List<Class<?>> functionProviders = new ArrayList<>();
  final List<LineHandler> lineHandlers = new ArrayList<>();
  final List<ConnectionListener> connectionListeners = new ArrayList<>();
  final List<PlayerListener> playerListeners = new ArrayList<>();
  final List<ObjectListener> objectListeners = new ArrayList<>();
  final List<DumpListener> dumpListeners = new ArrayList<>();
  SectionHandler section;
  final List<ScriptLanguage> scriptLanguages = new ArrayList<>();
  final Map<String, HttpRoute> httpRoutes = new LinkedHashMap<>();

  ModuleContext(MushModule module, MushConfig config, Database database) {
    this.module = module;
    this.config = config;
    this.database = database;
  }

  /** The module being installed. */
  public MushModule module() {
    return module;
  }

  public MushConfig config() {
    return config;
  }

  public Database database() {
    return database;
  }

  /**
   * Takes over config directive {@code name} and returns its value: see {@link MushConfig#claim}.
   */
  public String setting(String name, String defaultValue, String description) {
    return config.claim(name, defaultValue, description);
  }

  /** {@link #setting} for a directive in C's catalog, with C's default and description. */
  public String setting(String name) {
    return config.claim(name, "", "");
  }

  /**
   * Keeps {@code value} as this game's {@code type} state, for the module's commands, functions and
   * hooks to find with {@code database.extension(type)}.
   */
  public <T> void state(Class<T> type, T value) {
    database.setExtension(type, value);
  }

  public void commands(CommandEntry... entries) {
    commands.addAll(Arrays.asList(entries));
  }

  /** The {@code @MushCommand} handlers of {@code providers} ({@link CommandScanner}). */
  public void commands(Class<?>... providers) {
    commands.addAll(CommandScanner.scan(providers));
  }

  public void functions(Class<?>... providers) {
    functionProviders.addAll(Arrays.asList(providers));
  }

  public void lineHandler(LineHandler handler) {
    lineHandlers.add(handler);
  }

  public void connectionListener(ConnectionListener listener) {
    connectionListeners.add(listener);
  }

  public void playerListener(PlayerListener listener) {
    playerListeners.add(listener);
  }

  public void objectListener(ObjectListener listener) {
    objectListeners.add(listener);
  }

  public void dumpListener(DumpListener listener) {
    dumpListeners.add(listener);
  }

  /**
   * Serves the HTTP requests whose path starts with {@code prefix} (such as {@code "/api/"}) with
   * {@code route}, when the server answers HTTP ({@code http_listen}).
   */
  public void http(String prefix, HttpRoute route) {
    httpRoutes.put(prefix, route);
  }

  /** Lets {@code @script} upload {@code language}'s scripts. */
  public void scriptLanguage(ScriptLanguage language) {
    scriptLanguages.add(language);
  }

  /**
   * Saves this module's state with the database's dumps, as a section named after the module:
   * {@code handler} turns it into rows at every dump and, after installation, loads the rows the
   * last dump had (if any) -- so {@code install} sets up the state a new game starts with, and a
   * loaded game replaces it.
   */
  public void persistent(SectionHandler handler) {
    section = handler;
  }
}
