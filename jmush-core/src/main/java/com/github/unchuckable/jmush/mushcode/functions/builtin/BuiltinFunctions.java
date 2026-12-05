package com.github.unchuckable.jmush.mushcode.functions.builtin;

import java.util.List;

/**
 * The hand-maintained list of builtin {@code @MushFunction} provider classes, passed to {@link
 * com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry#build(List)}. Lives here rather
 * than in {@code FunctionRegistry} so the registration machinery doesn't depend on the function
 * bodies (no package cycle between {@code functions} and {@code functions.builtin}) -- adding a
 * provider class means editing only this list.
 */
public final class BuiltinFunctions {

  private static final List<Class<?>> PROVIDERS =
      List.of(
          MathFunctions.class,
          StringFunctions.class,
          AnsiFunctions.class,
          ListFunctions.class,
          SetFunctions.class,
          InfoFunctions.class,
          AttributeFunctions.class,
          ObjectFunctions.class,
          LocationFunctions.class,
          LockFunctions.class,
          ZoneFunctions.class,
          VectorFunctions.class,
          VariableFunctions.class,
          StructureFunctions.class,
          RegexpFunctions.class,
          RandomFunctions.class,
          TimeFunctions.class,
          RegisterFunctions.class,
          ControlFunctions.class,
          PatchFunctions.class,
          SearchFunctions.class);

  private BuiltinFunctions() {
    // static holder class, do not instantiate
  }

  /** Every builtin provider class, in registration order. */
  public static List<Class<?>> providers() {
    return PROVIDERS;
  }
}
