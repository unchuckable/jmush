package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.LBUF_SIZE_MINUS_ONE;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkOneOrTwoArgs;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.pad;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.List;
import java.util.Locale;

/**
 * Character-level string functions: length, case, substring, trimming/padding, and the
 * substring-separator {@code before}/{@code after} pair. Element-oriented list functions live in
 * {@link ListFunctions}; argument/separator/splitting helpers shared by both live in {@link
 * BuiltinSupport}.
 */
public final class StringFunctions {

  private StringFunctions() {
    // static provider class, do not instantiate
  }

  @MushFunction(name = "cat")
  public static Value cat(ExecutionContext ctx, List<Value> args) {
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < args.size(); i++) {
      if (i > 0) {
        builder.append(' ');
      }
      builder.append(args.get(i).asString());
    }
    return Value.of(builder.toString());
  }

  // functions.c's strlen() runs the argument through strip_ansi() first -- jmush never produces
  // ANSI escape codes yet (see DESIGN.md's deferred "ANSI-aware string handling" item), so plain
  // String.length() is equivalent for now. catenateArgs = true: STRLEN has nargs = -1 in
  // functions.c's table, so its argument is never comma-split (oracle-verified strlen(a,b) is 3,
  // the length of literal "a,b", not an arg-count error) -- see @MushFunction#catenateArgs.
  @MushFunction(name = "strlen", catenateArgs = true)
  public static Value strlen(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.asString().length());
  }

  /**
   * {@code lcstr(str)}. Lowercases the whole string. {@code catenateArgs = true} (see {@link
   * #strlen}'s note and {@code @MushFunction#catenateArgs}): {@code str} is never comma-split, so
   * {@code lcstr(a,add(1,2))} is {@code "a,add(1,2)"} (the literal, unevaluated text -- {@code
   * add(1,2)}'s own {@code (} never gets a function-check chance, since the one-shot check was
   * already burned on the failed {@code "a,add"} name candidate), not {@code "a,3"} -- while {@code
   * lcstr(add(1,2))} (no comma) evaluates normally to {@code "3"}.
   *
   * <p>Uses {@link Locale#ROOT} so behavior doesn't vary with the JVM's default locale (e.g.
   * Turkish {@code tr} would otherwise map {@code I}/{@code i} unexpectedly). This is deliberately
   * *not* the same question as whether case-folding should be ASCII-only to match the C reference
   * exactly (e.g. {@code Locale.ROOT} still folds {@code ß} to {@code SS}, changing string length)
   * -- that's an open oracle-verification item, tracked separately, not addressed here.
   */
  @MushFunction(name = "lcstr", catenateArgs = true)
  public static Value lcstr(ExecutionContext ctx, Value str) {
    return Value.of(str.asString().toLowerCase(Locale.ROOT));
  }

  /** {@code ucstr(str)} -- like {@link #lcstr}, but uppercases. */
  @MushFunction(name = "ucstr", catenateArgs = true)
  public static Value ucstr(ExecutionContext ctx, Value str) {
    return Value.of(str.asString().toUpperCase(Locale.ROOT));
  }

  /**
   * {@code capstr(str)} -- like {@link #lcstr}/{@link #ucstr} (same {@code catenateArgs}
   * semantics), but leaves {@code str} otherwise unchanged and uppercases only its first character
   * (a no-op via {@link Character#toUpperCase} if that character isn't a cased letter). Empty
   * {@code str} (including zero args, since {@code catenateArgs} parses an empty span to {@code
   * Value.of("")}) returns {@code ""}.
   */
  @MushFunction(name = "capstr", catenateArgs = true)
  public static Value capstr(ExecutionContext ctx, Value str) {
    return Value.of(StringUtils.capitalize(str.asString()));
  }

  /**
   * {@code strmatch(str, pattern)}. {@code "1"} if the whole of {@code str} wildcard-matches {@code
   * pattern} (see {@link WildcardMatcher}, the same matcher {@code switch()} and {@code match()}
   * use), else {@code "0"}. Exactly two arguments (functions.c's {@code nargs = 2}).
   */
  @MushFunction(name = "strmatch")
  public static Value strmatch(ExecutionContext ctx, Value str, Value pattern) {
    return Value.of(WildcardMatcher.matches(pattern.asString(), str.asString()) ? "1" : "0");
  }

  /**
   * {@code left(str, n)}. {@code n} is {@code atoi()}-truncated (lenient). Returns "" if the string
   * is empty or {@code n < 1}; otherwise the first {@code n} chars, silently clamped to the
   * string's length if {@code n} overshoots -- never an error either direction. Not ANSI-aware (see
   * {@link #strlen} note).
   */
  @MushFunction(name = "left")
  public static Value left(ExecutionContext ctx, Value str, Value n) {
    String s = str.asString();
    long count = n.atoi();
    if (s.isEmpty() || count < 1) {
      return Value.of("");
    }
    return Value.of(s.substring(0, (int) Math.min(count, s.length())));
  }

  /** {@code right(str, n)} -- same rules as {@link #left}, but returns the last {@code n} chars. */
  @MushFunction(name = "right")
  public static Value right(ExecutionContext ctx, Value str, Value n) {
    String s = str.asString();
    long count = n.atoi();
    if (s.isEmpty() || count < 1) {
      return Value.of("");
    }
    int start = (int) Math.max(0, s.length() - count);
    return Value.of(s.substring(start));
  }

  /**
   * {@code mid(str, start, len)}. Both args {@code atoi()}-truncated. Unlike {@link #left}/{@link
   * #right}, negative or too-large (see {@link BuiltinSupport#LBUF_SIZE_MINUS_ONE}) input is an
   * error ({@link MushErrors#OUT_OF_RANGE}), not silently clamped -- after {@code atoi()}'s 32-bit
   * wrap, so {@code mid(abcdef,4294967297,2)} is {@code bc}, not an error (oracle-verified).
   * Returns "" (not an error) if {@code start} is past the end of the string or {@code len == 0};
   * otherwise clamps {@code start + len} down to the string's length.
   */
  @MushFunction(name = "mid")
  public static Value mid(ExecutionContext ctx, Value str, Value startArg, Value lenArg) {
    long start = startArg.atoi();
    long len = lenArg.atoi();
    if (start < 0 || len < 0 || start > LBUF_SIZE_MINUS_ONE || len > LBUF_SIZE_MINUS_ONE) {
      throw new MushValueException(MushErrors.OUT_OF_RANGE);
    }
    String s = str.asString();
    if (start >= s.length() || len == 0) {
      return Value.of("");
    }
    int end = (int) Math.min(start + len, s.length());
    return Value.of(s.substring((int) start, end));
  }

  /**
   * {@code trim(str[, side[, char]])}. {@code side} is {@code "l"}/{@code "r"} (case-insensitive)
   * to trim only that end, anything else (including omitted) trims both. {@code char} is a single
   * trim character (see {@link BuiltinSupport#parseFillChar}), defaulting to space.
   */
  // No annotation arity: C's fun_trim returns "" for zero arguments *before* its own 1-3 range
  // check (oracle-verified trim() and trim(%q9) are empty), which a registry-level check can't
  // express.
  @MushFunction(name = "trim")
  public static Value trim(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("TRIM", args, 1, 3);
    String s = args.get(0).asString();
    String side = args.size() > 1 ? args.get(1).asString() : "";
    char trimChar = sepArg(args, 2);
    boolean trimLeft = !"r".equalsIgnoreCase(side);
    boolean trimRight = !"l".equalsIgnoreCase(side);

    int start = 0;
    int end = s.length();
    if (trimLeft) {
      while (start < end && s.charAt(start) == trimChar) {
        start++;
      }
    }
    if (trimRight) {
      while (end > start && s.charAt(end - 1) == trimChar) {
        end--;
      }
    }
    return Value.of(s.substring(start, end));
  }

  /**
   * {@code ljust(str, width[, fillchar])}. {@code width} is {@code atoi()}-truncated. Pads on the
   * right with {@code fillchar} (see {@link BuiltinSupport#parseFillChar}, defaulting to space); if
   * {@code width} doesn't exceed the string's length (including a negative width), the string is
   * returned unchanged -- this never truncates. Output past LBUF_SIZE-1 is silently truncated, not
   * an error (see {@link BuiltinSupport#pad}).
   */
  @MushFunction(name = "ljust", minArgs = 2, maxArgs = 3)
  public static Value ljust(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char fill = sepArg(args, 2);
    long spaces = width - s.length();
    if (spaces <= 0) {
      return Value.of(s);
    }
    return pad(s, fill, 0, spaces);
  }

  /**
   * {@code rjust(str, width[, fillchar])} -- like {@link #ljust}, but pads on the left, including
   * the same LBUF truncation.
   */
  @MushFunction(name = "rjust", minArgs = 2, maxArgs = 3)
  public static Value rjust(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char fill = sepArg(args, 2);
    long spaces = width - s.length();
    if (spaces <= 0) {
      return Value.of(s);
    }
    return pad(s, fill, spaces, 0);
  }

  /**
   * {@code before(str[, sep])} / {@code after(str[, sep])}. {@code sep} is an arbitrary-length
   * literal substring (not a single char, not a wildcard), defaulting to {@code " "} if omitted or
   * empty. Zero args returns {@code ""} (oracle-verified, same {@code nfargs == 0} pattern as
   * {@link ListFunctions#words}/{@link ListFunctions#first}/{@link ListFunctions#rest}); see {@link
   * BuiltinSupport#checkOneOrTwoArgs} for the 1-2 arg range and its exact error wording.
   * <b>Only</b> if {@code sep} ends up exactly a single space does {@code str} get
   * leading/trailing-trimmed first ({@code trim_space_sep(str,' ')}, i.e. plain {@link
   * String#trim}) -- oracle-verified {@code before(hello world,wor)} is {@code "hello "}
   * (untrimmed, {@code sep} isn't a space) vs {@code before( a b c )} is {@code "a"} (trimmed
   * first, default {@code sep} is a space). The search itself is a plain literal substring find --
   * {@code String.indexOf(String)} is exactly equivalent to functions.c's char-by-char {@code
   * index()} + {@code strncmp} scan, no need to hand-roll it. {@code before()} returns everything
   * up to (not including) the match, or the whole (possibly-trimmed) string if there's no match;
   * {@code after()} returns everything after the match, or {@code ""} if there's no match.
   */
  @MushFunction(name = "before")
  public static Value before(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("BEFORE", args);
    if (args.isEmpty()) {
      return Value.of("");
    }
    String bp = args.get(0).asString();
    String mp = args.size() > 1 ? args.get(1).asString() : "";
    if (mp.isEmpty()) {
      mp = " ";
    }
    if (mp.equals(" ")) {
      bp = trimSpaceSep(bp, ' ');
    }
    int idx = bp.indexOf(mp);
    return Value.of(idx < 0 ? bp : bp.substring(0, idx));
  }

  /** See {@link #before} -- same rules, but returns everything after the match. */
  @MushFunction(name = "after")
  public static Value after(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("AFTER", args);
    if (args.isEmpty()) {
      return Value.of("");
    }
    String bp = args.get(0).asString();
    String mp = args.size() > 1 ? args.get(1).asString() : "";
    if (mp.isEmpty()) {
      mp = " ";
    }
    if (mp.equals(" ")) {
      bp = trimSpaceSep(bp, ' ');
    }
    int idx = bp.indexOf(mp);
    return Value.of(idx < 0 ? "" : bp.substring(idx + mp.length()));
  }

  /**
   * {@code repeat(str, n)}. {@code n} is {@code atoi()}-truncated. {@code n < 1}, or an empty
   * {@code str}, silently returns {@code ""}; {@code n == 1} returns {@code str} unchanged.
   * Otherwise concatenates {@code n} copies of {@code str} -- but functions.c bounds-checks {@code
   * str}'s length, {@code n} itself, and their product against {@code LBUF_SIZE - 1} (the same
   * {@link BuiltinSupport#LBUF_SIZE_MINUS_ONE} {@link #mid} uses) first, erroring {@link
   * MushErrors#STRING_TOO_LONG} if any is exceeded (oracle-verified {@code repeat(a,999999)}) --
   * checked in that order so the multiplication only runs once both operands are individually
   * known-small, no overflow handling needed.
   */
  @MushFunction(name = "repeat")
  public static Value repeat(ExecutionContext ctx, Value str, Value n) {
    long times = n.atoi();
    String s = str.asString();
    if (times < 1 || s.isEmpty()) {
      return Value.of("");
    }
    if (times == 1) {
      return Value.of(s);
    }
    long len = s.length();
    if (len > LBUF_SIZE_MINUS_ONE
        || times > LBUF_SIZE_MINUS_ONE
        || len * times > LBUF_SIZE_MINUS_ONE) {
      return Value.of(MushErrors.STRING_TOO_LONG);
    }
    StringBuilder result = new StringBuilder();
    for (long i = 0; i < times; i++) {
      result.append(s);
    }
    return Value.of(result.toString());
  }

  /**
   * {@code space(n)}. Empty/missing {@code n} returns a single space. Otherwise {@code n} is {@code
   * atoi()}-truncated, except for one asymmetric wrinkle matching functions.c's {@code fun_space}
   * exactly: if the lenient parse gives {@code < 1}, the result defaults to a single space
   * <b>unless</b> {@code n}'s raw text is a strict, cleanly-formatted integer literal (see {@link
   * #isStrictInteger}) <b>and</b> that value is exactly {@code 0} -- in which case the result is
   * {@code ""} (zero spaces), not one. So {@code space(0)} is {@code ""}, but {@code
   * space(-5)}/{@code space(abc)}/{@code space(0.0)} (not strictly-formatted, or non-zero) are all
   * a single space -- all oracle-verified. Output past LBUF_SIZE-1 is silently truncated, not an
   * error (see {@link BuiltinSupport#pad}).
   */
  @MushFunction(name = "space")
  public static Value space(ExecutionContext ctx, Value n) {
    String s = n.asString();
    long num = s.isEmpty() ? 1 : n.atoi();
    if (num < 1 && !(isStrictInteger(s) && num == 0)) {
      num = 1;
    }
    return pad("", ' ', num, 0);
  }

  /**
   * Mirrors functions.c's {@code is_integer()} exactly: optional leading whitespace, an optional
   * single {@code +}/{@code -} (must be followed by at least one more char), at least one digit,
   * only digits after that, optional trailing whitespace, and nothing else. Deliberately distinct
   * from {@link Value#atoi} (lenient truncation) and {@link Value#asInt} (strict but throwing) --
   * this is a yes/no check on the raw text's format, needed only by {@link #space}.
   */
  private static boolean isStrictInteger(String s) {
    int i = 0;
    int n = s.length();
    while (i < n && Character.isWhitespace(s.charAt(i))) {
      i++;
    }
    if (i < n && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i >= n) {
        return false;
      }
    }
    if (i >= n || !Character.isDigit(s.charAt(i))) {
      return false;
    }
    while (i < n && Character.isDigit(s.charAt(i))) {
      i++;
    }
    while (i < n && Character.isWhitespace(s.charAt(i))) {
      i++;
    }
    return i == n;
  }

  /**
   * {@code center(str, width[, sep])}. {@code sep} defaults to space (see {@link
   * BuiltinSupport#parseFillChar}, strict one-char validation -- oracle-verified {@code
   * center(hi,6,xy)} errors {@link MushErrors#SEPARATOR_MUST_BE_ONE_CHARACTER}, unlike {@code
   * index()}'s laxer handling). {@code width} is {@code atoi()}-truncated. If {@code str}'s length
   * is already {@code >= width} (covers {@code width <= 0} automatically), returns {@code str}
   * unchanged -- never an error, never truncates (oracle-verified {@code center(hi,0)}/{@code
   * center(hi,-3)} both {@code "hi"}). Otherwise pads both sides with {@code sep}: {@code leadChars
   * = width/2 - len/2} (plain integer division both terms -- functions.c's literal {@code + .5}
   * float promotion is a no-op once truncated back to an int, so it's dropped here), {@code
   * trailChars = width - leadChars - len}. Output past LBUF_SIZE-1 is silently truncated, not an
   * error (see {@link BuiltinSupport#pad}).
   */
  @MushFunction(name = "center", minArgs = 2, maxArgs = 3)
  public static Value center(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char sep = sepArg(args, 2);
    long len = s.length();
    // C clamps width before anything else, so an over-long width shifts the centering point
    // (oracle-verified: center(hi,8000) puts "hi" at offset 3998, as center(hi,7999) does)
    width = Math.min(width, LBUF_SIZE_MINUS_ONE);
    if (len >= width) {
      return Value.of(s);
    }
    long leadChars = width / 2 - len / 2;
    long trailChars = width - leadChars - len;
    return pad(s, sep, leadChars, trailChars);
  }
}
