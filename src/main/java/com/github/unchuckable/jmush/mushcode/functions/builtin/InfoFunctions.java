package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/**
 * Server-information functions ({@code version()} so far; later {@code mudname}, {@code starttime},
 * {@code restarts}, {@code config}, ...), which will read from the configuration layer once it
 * exists.
 */
public final class InfoFunctions {

  /**
   * What {@code version()} reports: C's {@code mudstate.version}, which is build-specific. For now
   * this is the oracle build's exact string, so existing softcode that inspects it sees what it saw
   * before. Production's string (likely different: it's not vanilla 3.0-p4) should replace it,
   * ideally via the configuration layer.
   */
  static final String VERSION = "TinyMUSH version 3.0 patchlevel 4 #2 [05/08/2002]";

  private InfoFunctions() {
    // static provider class, do not instantiate
  }

  /** {@code version()}: see {@link #VERSION}. */
  @MushFunction(name = "version")
  public static Value version(ExecutionContext ctx) {
    return Value.of(VERSION);
  }
}
