package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.ArrayList;
import java.util.List;

/**
 * The built-in function registry and a parser over it, built once for every test class that needs
 * them: building the registry reflects over every provider class, and the parser keeps no
 * per-evaluation state (tests run sequentially, so its parse cache can be shared too).
 */
public final class TestParsers {

  /** Every built-in function (the side-effect ones included), no aliases. */
  public static final FunctionRegistry BUILTINS = FunctionRegistry.build(providers());

  private static List<Class<?>> providers() {
    List<Class<?>> providers = new ArrayList<>(BuiltinFunctions.providers());
    providers.addAll(BuiltinCommands.functionProviders());
    return providers;
  }

  /** A parser over {@link #BUILTINS}. */
  public static final MushcodeParser PARSER = new MushcodeParser(BUILTINS);

  private TestParsers() {}
}
