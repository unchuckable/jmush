package com.github.unchuckable.jmush.persist;

import java.io.IOException;
import java.util.Optional;

/**
 * Where dumps go -- the one thing a storage implementation provides. The game never reads a store
 * during play: {@link #load()} once at startup, {@link #save} or {@link #update} at every dump. A
 * dump must never change the existing one in place: it writes a new one and switches to it
 * atomically, so a crash leaves the old dump or the new one. Dumps may come from another thread
 * than the game's, but never two at a time.
 */
public interface Store {

  /** The last dump, or empty if there is none yet. */
  Optional<Snapshot> load() throws IOException;

  /** Whether there is a last dump for {@link #update} to build on. */
  boolean exists();

  /** Saves {@code all}, whatever was there. On an exception the last dump is untouched. */
  void save(Snapshot all) throws IOException;

  /**
   * Saves {@code changes} on top of the last dump, which must exist. On an exception the last dump
   * is untouched.
   */
  void update(Changes changes) throws IOException;
}
