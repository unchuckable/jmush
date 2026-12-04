package com.github.unchuckable.jmush.mushcode;

/**
 * Named constants for {@code #-1 ...} error strings shared across many functions, so there's
 * exactly one spot to get each shared message right and verify against the oracle. Not for
 * genuinely one-off, function-specific error text.
 */
public final class MushErrors {

  /**
   * Oracle-verified, directly observed literal: genuinely variadic functions declared {@code
   * FN_VARARGS} in {@code functions.c}'s table (e.g. {@code add}/{@code mul}/{@code and}/{@code
   * or}/{@code xor}) enforce their own minimum-argument-count check in the function body rather
   * than via {@code eval.c}'s central {@code nargs}-based dispatch, and all use this exact message.
   */
  public static final String TOO_FEW_ARGUMENTS = "#-1 TOO FEW ARGUMENTS";

  /** Oracle-verified, directly observed literal: {@code div()}/{@code fdiv()} on a zero divisor. */
  public static final String DIVIDE_BY_ZERO = "#-1 DIVIDE BY ZERO";

  /**
   * Oracle-verified, directly observed literal: {@code setq()} with a register whose {@code atoi}
   * is outside 0-9 (3.0 has only the digit registers {@code %q0}-{@code %q9}, matching {@link
   * com.github.unchuckable.jmush.mushcode.expressions.RegisterExpression}).
   */
  public static final String INVALID_GLOBAL_REGISTER = "#-1 INVALID GLOBAL REGISTER";

  /**
   * Best-effort placeholder, not yet oracle-verified: {@code mid()} on a negative {@code start} or
   * {@code len}.
   */
  public static final String OUT_OF_RANGE = "#-1 OUT OF RANGE";

  /**
   * Best-effort placeholder, not yet oracle-verified: a fill/trim/separator character argument
   * (e.g. {@code ljust()}/{@code rjust()}/{@code trim()}) longer than one character.
   */
  public static final String SEPARATOR_MUST_BE_ONE_CHARACTER =
      "#-1 SEPARATOR MUST BE ONE CHARACTER";

  /**
   * Oracle-verified, directly observed literal: {@code repeat()} whose result would overflow LBUF.
   */
  public static final String STRING_TOO_LONG = "#-1 STRING TOO LONG";

  /**
   * Oracle-verified, directly observed literal: an object argument that matches nothing (e.g.
   * {@code pfind()}, {@code lattr()}, {@code config()}'s unknown directive).
   */
  public static final String NO_MATCH = "#-1 NO MATCH";

  /**
   * Oracle-verified, directly observed literal: an object-inspecting function whose executor may
   * not look at its argument (e.g. {@code lparent()}, {@code haspower()}, {@code locate()}).
   */
  public static final String PERMISSION_DENIED = "#-1 PERMISSION DENIED";

  /**
   * Oracle-verified, directly observed literal: {@code type()}/{@code hasflag()}/{@code
   * haspower()}/{@code lock()} on something that matches nothing.
   */
  public static final String NOT_FOUND = "#-1 NOT FOUND";

  private MushErrors() {
    // static holder, do not instantiate
  }
}
