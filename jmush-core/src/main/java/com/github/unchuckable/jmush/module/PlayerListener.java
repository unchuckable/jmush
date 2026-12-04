package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/** Told about new players, where C 3.0's {@code create_player} joins them to default channels. */
@FunctionalInterface
public interface PlayerListener {

  /** {@code player} was just created ({@code guest}: as a guest character). */
  void created(ExecutionContext ctx, MushObject player, boolean guest);
}
