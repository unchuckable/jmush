package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;

/**
 * The built-in function registry and a parser over it, built once for every test class that needs
 * them: building the registry reflects over every provider class, and the parser keeps no
 * per-evaluation state (tests run sequentially, so its parse cache can be shared too).
 */
public final class TestParsers {

  /** Every built-in function, no aliases. */
  public static final FunctionRegistry BUILTINS =
      FunctionRegistry.build(BuiltinFunctions.providers());

  /** A parser over {@link #BUILTINS}. */
  public static final MushcodeParser PARSER = new MushcodeParser(BUILTINS);

  private TestParsers() {}
}
