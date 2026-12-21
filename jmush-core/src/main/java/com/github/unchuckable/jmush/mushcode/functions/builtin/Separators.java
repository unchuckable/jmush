package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.Value;

/**
 * The separator rules of the built-in functions, for function bodies outside this package (modules'
 * functions): C's {@code delim_check}.
 */
public final class Separators {

  private Separators() {}

  /**
   * An output-separator argument, {@code delim_check} with {@code allow_special}: empty means a
   * space, {@code @@} none, a CR/LF pair (what {@code %r} evaluates to) CRLF, one character itself;
   * anything longer throws {@code #-1 SEPARATOR MUST BE ONE CHARACTER} (a {@code
   * MushValueException}). Returned as the text to put between elements.
   */
  public static String output(Value value) {
    return BuiltinSupport.parseOutputSeparator(value);
  }
}
