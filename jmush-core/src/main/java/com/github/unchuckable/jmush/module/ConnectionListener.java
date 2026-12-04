package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * Told when players connect and disconnect, where C 3.0 calls comsys: on every connection after the
 * "has connected" message and before {@code @aconnect}; on a player's last disconnection after its
 * CONNECTED flag is cleared and before {@code @adisconnect}.
 */
public interface ConnectionListener {

  /** {@code player} connected (or reconnected: another connection was already open). */
  default void connected(ExecutionContext ctx, MushObject player) {}

  /** {@code player}'s last connection closed. */
  default void disconnected(ExecutionContext ctx, MushObject player) {}
}
