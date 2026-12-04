package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

public final class RegisterFunctions {

  /**
   * Sets the {@code %q<digit>} register and returns "" (side-effect only, oracle-verified). 3.0 has
   * only the digit registers {@code %q0}-{@code %q9} -- see {@link #setRegister} for how the
   * register argument is read.
   */
  @MushFunction(name = "setq")
  public static Value setq(ExecutionContext ctx, Value register, Value value) {
    setRegister(ctx, register, value);
    return Value.of("");
  }

  /**
   * Like {@link #setq}, but also returns {@code value} itself rather than "" (oracle-verified:
   * {@code setr(0,add)%q0} -> {@code "addadd"}, vs. {@code setq(0,add)%q0} -> {@code "add"}).
   */
  @MushFunction(name = "setr")
  public static Value setr(ExecutionContext ctx, Value register, Value value) {
    setRegister(ctx, register, value);
    return value;
  }

  /**
   * Sets {@code %q<register>}, or throws {@code #-1 INVALID GLOBAL REGISTER} (which the function
   * registry returns as the result) if the register's {@code atoi} isn't 0-9 -- C's {@code
   * fun_setq} reads it with {@code atoi}, so {@code 1abc} is register 1 and {@code a} or an empty
   * name is register 0 (oracle-verified; 3.0 has no letter-named registers).
   */
  private static void setRegister(ExecutionContext ctx, Value register, Value value) {
    int index = register.atoi();
    if (!CommandState.isValidRegister(index)) {
      throw new MushValueException(MushErrors.INVALID_GLOBAL_REGISTER);
    }
    ctx.command().setRegister(index, value);
  }

  private RegisterFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * {@code r(n)}: register {@code %qn} ({@code atoi}); {@code #-1 INVALID GLOBAL REGISTER} outside
   * 0-9.
   */
  @MushFunction(name = "r")
  public static Value r(ExecutionContext ctx, Value register) {
    int n = register.atoi();
    if (!CommandState.isValidRegister(n)) {
      return Value.of(MushErrors.INVALID_GLOBAL_REGISTER);
    }
    return ctx.command().getRegister(n);
  }
}
