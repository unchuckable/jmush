package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * A hook into {@code process_command}: offered every command line after the single-character
 * lead-ins and before {@code home}, exits and the built-in table -- where C 3.0 checks comsys
 * channel aliases.
 */
@FunctionalInterface
public interface LineHandler {

  /**
   * Whether this handler took {@code line} (space-compressed if {@code space_compress} is on,
   * leading spaces gone), run by {@code ctx}'s executor; if so, nothing else sees it.
   */
  boolean handle(ExecutionContext ctx, String line);
}
