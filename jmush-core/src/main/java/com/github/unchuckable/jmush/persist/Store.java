package com.github.unchuckable.jmush.persist;

import java.io.IOException;
import java.util.Optional;

/**
 * Where dumps go -- the one thing a storage implementation provides. The game never reads a store
 * during play: {@link #load()} once at startup, {@link #save} at every dump. A save must never
 * change the existing dump in place: it writes a new one and switches to it atomically, so a crash
 * leaves the old dump or the new one.
 */
public interface Store {

  /** The last dump, or empty if there is none yet. */
  Optional<Snapshot> load() throws IOException;

  /**
   * Saves {@code changes} on top of the last dump (or, if {@link Changes#fresh()}, the full state
   * as the first one). On an exception the last dump is untouched.
   */
  void save(Changes changes) throws IOException;
}
