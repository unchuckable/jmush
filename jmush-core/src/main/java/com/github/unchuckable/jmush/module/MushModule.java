package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.Game;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * An optional subsystem -- comsys, a bulletin board, ... -- that a game enables with a {@code
 * module <name>} line in its config. Modules are found on the class path and in the game's module
 * directory ({@link ModuleLoader}), each jar there in its own class loader; a module jar declares
 * its implementation in {@code META-INF/services/com.github.unchuckable.jmush.module.MushModule} (a
 * public class with a public no-argument constructor).
 *
 * <p>A fresh instance is made for every game, and {@link #install} is called once, before the game
 * starts: it reads its configuration and registers what it adds ({@link ModuleContext}). Keep
 * per-game state in the database ({@link ModuleContext#state}), never in static fields.
 */
public interface MushModule {

  /** The name a {@code module} line enables it by: lowercase, no spaces (e.g. {@code comsys}). */
  String name();

  /** Registers this module's commands, functions and hooks for one game. */
  void install(ModuleContext context);

  /**
   * Called once when a server starts, with the game loaded and before any command runs: for work
   * better done now than when a player first needs it. Nothing the game could notice.
   */
  default void starting(Game game) {}

  /**
   * What this module adds to the game's {@code command} ({@code help} or {@code wizhelp}), in the
   * format of {@code text/help.txt}, or {@code null} for nothing: the resource {@code
   * <command>.txt} next to the module's class, unless overridden. {@code help modules} sends
   * players to its first topic. A topic the game's own help file has stays the game's.
   */
  default String help(String command) {
    try (InputStream in = getClass().getResourceAsStream(command + ".txt")) {
      return in == null ? null : new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      throw new UncheckedIOException("can't read the " + command + " of module " + name(), e);
    }
  }
}
