package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.List;

/**
 * Argument-parsing, list-splitting, and output-building helpers shared across the builtin provider
 * classes ({@link StringFunctions}, {@link ListFunctions}, {@link ControlFunctions}). Not itself a
 * provider -- it declares no {@code @MushFunction} methods and isn't registered.
 */
final class BuiltinSupport {

  // functions.c's LBUF_SIZE (alloc.h) -- mid() rejects a start/len past this, oracle-verified
  // (mid(hello,8000,2) errors, mid(hello,7999,2) doesn't). Known, accepted gap: a start/len
  // literal that overflows a 64-bit long (e.g. a 20-digit number) won't trip this check the same
  // way the C reference's own (implementation-defined) overflow behavior does -- Value.atoi()
  // collapses any unparseable-as-long input to 0 rather than replicating C's overflow value,
  // and reworking that shared, widely-used contract isn't worth it for this vanishingly-unlikely
  // input shape.
  static final long LBUF_SIZE_MINUS_ONE = 7999;

  private BuiltinSupport() {
    // static helper class, do not instantiate
  }

  /**
   * Shared fill/trim/separator-character validation (C {@code delim_check}): empty means {@code
   * defaultChar}, exactly one char is used as-is, more than one is {@link
   * MushErrors#SEPARATOR_MUST_BE_ONE_CHARACTER} -- not "use the first character". Used directly by
   * {@code iter()} (whose {@code sep}/{@code osep} are lazily evaluated {@code Expression}s), and
   * via {@link #sepArg} by every eager function.
   */
  static char parseFillChar(Value value, char defaultChar) {
    String s = value.asString();
    if (s.isEmpty()) {
      return defaultChar;
    }
    if (s.length() > 1) {
      throw new MushValueException(MushErrors.SEPARATOR_MUST_BE_ONE_CHARACTER);
    }
    return s.charAt(0);
  }

  /**
   * The optional single-character separator/fill argument at {@code index}: space if absent,
   * otherwise validated by {@link #parseFillChar} (also defaulting to space when empty).
   */
  static char sepArg(List<Value> args, int index) {
    return args.size() > index ? parseFillChar(args.get(index), ' ') : ' ';
  }

  /**
   * Shared arity check for functions whose valid shapes are zero args (a sentinel case each caller
   * handles itself), one, or two -- {@code words}/{@code first}/{@code rest}/{@code
   * revwords}/{@code before}/{@code after}. {@link
   * com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry}'s generic {@code
   * minArgs}/{@code maxArgs} check can't express this: anything above two must read {@code "1 OR 2
   * ARGUMENTS"}, not the {@code "BETWEEN 0 AND 2"} a {@code minArgs = 0} annotation would generate
   * (oracle-verified via {@code words(a,b,c)} and {@code before(a,b,c)}). So these methods take the
   * registry's default (unchecked) arity and validate it here instead.
   */
  static void checkOneOrTwoArgs(String name, List<Value> args) {
    if (args.size() > 2) {
      throw new MushValueException("#-1 FUNCTION (" + name + ") EXPECTS 1 OR 2 ARGUMENTS");
    }
  }

  /**
   * Full list split, choosing the separator-dependent rule oracle-verified across {@code iter()},
   * {@code words()}, {@code first()}, {@code match()}, and {@code revwords()}: the default space
   * separator collapses runs and trims ({@link #splitCompressed}), any other separator does a
   * plain, non-collapsing split ({@link #splitLiteral}).
   */
  static String[] splitList(String list, char sep) {
    return sep == ' ' ? splitCompressed(list) : splitLiteral(list, sep);
  }

  /**
   * Splits on runs of {@code ' '}, trimming leading/trailing spaces first (no regex) -- C {@code
   * trim_space_sep}/{@code split_token}/{@code next_token} semantics for the space separator.
   */
  static String[] splitCompressed(String list) {
    String trimmed = list.trim();
    int n = trimmed.length();
    if (n == 0) {
      return new String[0];
    }
    List<String> parts = new ArrayList<>();
    int i = 0;
    while (i < n) {
      int start = i;
      while (i < n && trimmed.charAt(i) != ' ') {
        i++;
      }
      parts.add(trimmed.substring(start, i));
      while (i < n && trimmed.charAt(i) == ' ') {
        i++;
      }
    }
    return parts.toArray(new String[0]);
  }

  /** Plain, non-collapsing split on a single literal char (no regex). */
  static String[] splitLiteral(String list, char sep) {
    if (list.isEmpty()) {
      return new String[0];
    }
    List<String> parts = new ArrayList<>();
    int start = 0;
    for (int i = 0; i < list.length(); i++) {
      if (list.charAt(i) == sep) {
        parts.add(list.substring(start, i));
        start = i + 1;
      }
    }
    parts.add(list.substring(start));
    return parts.toArray(new String[0]);
  }

  /**
   * Returns {@code s} with {@code lead} copies of {@code fill} before it and {@code trail} copies
   * after it -- the shared body of {@code ljust}/{@code rjust}/{@code center}/{@code space}, and
   * the single place their output is bounded: a total length past {@link #LBUF_SIZE_MINUS_ONE}
   * returns {@link MushErrors#STRING_TOO_LONG} instead of building the string (the C server can't
   * exceed LBUF by construction; here an unchecked width could OOM the JVM). {@code lead}/{@code
   * trail} must be non-negative.
   */
  static Value pad(String s, char fill, long lead, long trail) {
    long total = lead + s.length() + trail;
    if (total > LBUF_SIZE_MINUS_ONE) {
      return Value.of(MushErrors.STRING_TOO_LONG);
    }
    StringBuilder result = new StringBuilder((int) total);
    appendRepeated(result, fill, lead);
    result.append(s);
    appendRepeated(result, fill, trail);
    return Value.of(result.toString());
  }

  private static void appendRepeated(StringBuilder builder, char c, long count) {
    for (long i = 0; i < count; i++) {
      builder.append(c);
    }
  }
}
