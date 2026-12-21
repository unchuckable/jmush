package com.github.unchuckable.jmush.mushcode;

/**
 * The subset of {@code eval.c}'s {@code EV_*} evaluation flags that are structural (decided once,
 * at parse time) rather than dependent on a specific evaluation's runtime values -- matching
 * jmush's parse-once/evaluate-many split. A record, compared by value (the parse cache keys on it);
 * {@code with*} methods return a new instance.
 *
 * <p>Only the flags with an observable effect in jmush today are modeled:
 *
 * <ul>
 *   <li>{@code functionCheck} (EV_FCHECK) -- whether {@code name(args)} is parsed as a function
 *       call at all, vs. left as literal text.
 *   <li>{@code strip} (EV_STRIP) -- whether a matched {@code {...}} group has its braces removed
 *       from the output.
 *   <li>{@code compressSpaces} (absence of EV_NO_COMPRESS) -- whether runs of spaces collapse to
 *       one.
 *   <li>{@code fmand} (EV_FMAND) -- whether a function-name candidate that fails to resolve is a
 *       hard {@code #-1 FUNCTION (name) NOT FOUND} error (aborting the rest of that scan -- {@code
 *       eval.c}'s {@code alldone = 1}) instead of the ordinary literal-text fallback. Only {@code
 *       [...]} forced-eval sets this -- see {@code MushcodeParser.handleForcedEval} and {@code
 *       expressions.MandatoryMatchExpression}.
 *   <li>{@code trace} -- the executor has the {@code TRACE} flag: every scan (C's {@code exec()}
 *       call) is wrapped in a {@code expressions.TraceExpression} that reports its text and result.
 *       A separate parse, so untraced trees carry no trace nodes at all; chosen by {@code
 *       MushcodeParser.evaluate}.
 *   <li>{@code bracketEval} (absence of EV_NOFCHECK) -- whether {@code [...]} is evaluated at all;
 *       without it a {@code [} is copied literally and scanning carries on inside ({@code
 *       subeval()}).
 * </ul>
 *
 * Not modeled (no observable effect yet, since the corresponding feature doesn't exist):
 * EV_NO_LOCATION (needs %l), EV_NOTRACE (nothing ported passes it yet), and EV_EVAL/EV_TOP/
 * EV_STRIP_TS/EV_STRIP_LS/EV_STRIP_ESC/EV_STRIP_AROUND (all narrower call-site concerns, not
 * general parse-time semantics).
 */
public record EvalFlags(
    boolean functionCheck,
    boolean strip,
    boolean compressSpaces,
    boolean fmand,
    boolean bracketEval,
    boolean trace) {

  /** Every flag off: the base the named sets are built from. */
  public static final EvalFlags NONE = new EvalFlags(false, false, false, false, false, false);

  /**
   * Matches typical top-level command evaluation (e.g. {@code think}): EV_FCHECK | EV_EVAL |
   * EV_TOP.
   */
  public static final EvalFlags DEFAULT =
      NONE.withFunctionCheck(true).withSpaceCompression(true).withBracketEval(true);

  /**
   * {@code EV_FIGNORE | EV_EVAL} ({@code EV_FIGNORE} is 0): no function check, so {@code add(1,2)}
   * stays text and only {@code [...]} evaluates -- what {@code s()}, {@code v()}, two-argument
   * {@code eval()} and {@code attr/value} lock keys use.
   */
  public static final EvalFlags FIGNORE = DEFAULT.withFunctionCheck(false);

  public EvalFlags withFunctionCheck(boolean enabled) {
    return new EvalFlags(enabled, strip, compressSpaces, fmand, bracketEval, trace);
  }

  public EvalFlags withStrip(boolean enabled) {
    return new EvalFlags(functionCheck, enabled, compressSpaces, fmand, bracketEval, trace);
  }

  public EvalFlags withSpaceCompression(boolean enabled) {
    return new EvalFlags(functionCheck, strip, enabled, fmand, bracketEval, trace);
  }

  public EvalFlags withFmand(boolean enabled) {
    return new EvalFlags(functionCheck, strip, compressSpaces, enabled, bracketEval, trace);
  }

  /** Without it, C's {@code EV_NOFCHECK}: {@code [...]} is left as text. */
  public EvalFlags withBracketEval(boolean enabled) {
    return new EvalFlags(functionCheck, strip, compressSpaces, fmand, enabled, trace);
  }

  /** With {@code enabled}, the parse reports every scan for {@code TRACE}. */
  public EvalFlags withTrace(boolean enabled) {
    return new EvalFlags(functionCheck, strip, compressSpaces, fmand, bracketEval, enabled);
  }
}
