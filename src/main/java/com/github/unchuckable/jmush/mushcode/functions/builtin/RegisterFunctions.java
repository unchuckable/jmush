package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

public final class RegisterFunctions {

  /**
   * Sets the {@code %q<digit>} register and returns "" (side-effect only, oracle-verified). Only
   * the digit registers {@code %q0}-{@code %q9} are modeled -- see {@link
   * MushErrors#INVALID_GLOBAL_REGISTER}.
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
   * registry returns as the result) for anything but 0-9.
   */
  private static void setRegister(ExecutionContext ctx, Value register, Value value) {
    long index = register.asInt(MushErrors.INVALID_GLOBAL_REGISTER);
    if (!CommandState.isValidRegister(index)) {
      throw new MushValueException(MushErrors.INVALID_GLOBAL_REGISTER);
    }
    ctx.command().setRegister((int) index, value);
  }

  private RegisterFunctions() {
    // static provider class, do not instantiate
  }
}
