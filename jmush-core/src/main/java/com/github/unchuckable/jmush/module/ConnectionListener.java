package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * Told when players connect and disconnect, where C 3.0 calls its subsystems: comsys on every
 * connection after the "has connected" message and before {@code @aconnect}, and on a player's last
 * disconnection after its CONNECTED flag is cleared and before {@code @adisconnect}; the mailer
 * when the login is recorded and as the last disconnection is announced.
 */
public interface ConnectionListener {

  /** {@code player} connected (or reconnected: another connection was already open). */
  default void connected(ExecutionContext ctx, MushObject player) {}

  /** {@code player}'s last connection closed. */
  default void disconnected(ExecutionContext ctx, MushObject player) {}

  /**
   * {@code player} logged in, in {@code record_login} after the failed-attempt and "Last connect
   * was from" reports (where C checks for {@code @mail}), after {@code @aconnect} was queued.
   */
  default void loggedIn(ExecutionContext ctx, MushObject player) {}

  /**
   * {@code player}'s last connection is closing: right after the "has disconnected" message, before
   * the WATCHER broadcast and while it is still CONNECTED (where C purges cleared {@code @mail}).
   */
  default void disconnecting(ExecutionContext ctx, MushObject player) {}
}
