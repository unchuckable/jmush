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
}
