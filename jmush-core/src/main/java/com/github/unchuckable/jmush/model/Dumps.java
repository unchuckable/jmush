package com.github.unchuckable.jmush.model;

/**
 * The database's dumps, as commands and the server see them ({@code @dump}, checkpoints, shutdown):
 * {@code persist.Persistence} when a server saves its database, else {@link #NONE}.
 */
public interface Dumps {

  /** Nothing is saved: dumps do nothing and report success. */
  Dumps NONE = () -> true;

  /** Writes a dump now; whether it worked (a failure is logged, the changes kept for the next). */
  boolean dump();

  /**
   * Starts a dump of the database as it is now, written while the game goes on; a failure is logged
   * and the changes kept for the next.
   */
  default void start() {
    dump();
  }

  /** {@code mudstate.dumping}: whether a {@link #start}ed dump is still being written. */
  default boolean running() {
    return false;
  }
}
