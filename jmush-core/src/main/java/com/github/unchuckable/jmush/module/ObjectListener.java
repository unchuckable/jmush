package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * Told about objects going away, where C 3.0 cleans up its subsystems: {@code destroy_obj}'s {@code
 * channel_clr} and {@code destroy_player}'s {@code comsys_chown}.
 */
public interface ObjectListener {

  /**
   * {@code object} is being destroyed ({@code destroy_obj}): it still has its type, name, owner and
   * attributes, and is wiped right after the listeners ran.
   */
  default void destroyed(ExecutionContext ctx, MushObject object) {}

  /**
   * The player {@code victim} is being destroyed and what it owned now belongs to {@code heir}
   * ({@code destroy_player}, before {@link #destroyed} for it).
   */
  default void playerDestroyed(ExecutionContext ctx, MushObject victim, MushObject heir) {}
}
