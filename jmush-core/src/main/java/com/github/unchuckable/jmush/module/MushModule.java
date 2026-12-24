package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.Game;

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
}
