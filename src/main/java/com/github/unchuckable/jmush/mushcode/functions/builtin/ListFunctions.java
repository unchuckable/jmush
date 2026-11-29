package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkOneOrTwoArgs;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitList;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.List;

/**
 * Element-oriented list functions (TinyMUSH 3.1's {@code funlist.c} split): counting, selecting,
 * matching, and reordering the elements of a separator-delimited list. Shared separator parsing and
 * list splitting live in {@link BuiltinSupport}; character-level string functions live in {@link
 * StringFunctions}.
 */
public final class ListFunctions {

  private ListFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * {@code words(list[,sep])}. Element count after splitting {@code list} on {@code sep} (default
   * space, see {@link BuiltinSupport#parseFillChar}) -- reuses {@link
   * BuiltinSupport#splitCompressed}/{@link BuiltinSupport#splitLiteral}, since functions.c's {@code
   * countwords} repeatedly calls {@code next_token} (same collapse-adjacent-run behavior as {@code
   * split_token}), which ends up fully collapsing all runs for the default separator, same as
   * {@code iter()}'s list-splitting. Zero args (not to be confused with an empty {@code list} arg)
   * returns {@code "0"}, oracle-verified.
   */
  @MushFunction(name = "words")
  public static Value words(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("WORDS", args);
    if (args.isEmpty()) {
      return Value.of("0");
    }
    String list = args.get(0).asString();
    char sep = sepArg(args, 1);
    String[] elements = splitList(list, sep);
    return Value.ofInt(elements.length);
  }

  /**
   * {@code first(list[,sep])}. First element after splitting {@code list} on {@code sep} (default
   * space, see {@link BuiltinSupport#parseFillChar}) -- since only the first element is kept, this
   * is equivalent to {@link BuiltinSupport#splitCompressed}/{@link BuiltinSupport#splitLiteral}
   * element {@code [0]}. Zero args, or an empty (post-trim, for the default separator) {@code
   * list}, both return {@code ""}, oracle-verified.
   */
  @MushFunction(name = "first")
  public static Value first(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("FIRST", args);
    if (args.isEmpty()) {
      return Value.of("");
    }
    String list = args.get(0).asString();
    char sep = sepArg(args, 1);
    String[] elements = splitList(list, sep);
    return Value.of(elements.length == 0 ? "" : elements[0]);
  }

  /**
   * {@code rest(list[,sep])}. Everything after the first element of {@code list}, split on {@code
   * sep} (default space, see {@link BuiltinSupport#parseFillChar}). Zero args returns {@code ""}.
   *
   * <p><b>Not</b> the same as joining {@code splitCompressed(list)[1..]} back together --
   * functions.c's {@code fun_rest} does a single {@code trim_space_sep} + {@code split_token} call,
   * not a full list split. {@code trim_space_sep} trims the leading/trailing run once, and {@code
   * split_token} skips the first token plus *only* the run of separators immediately following it
   * -- every other interior separator run in the remainder is returned raw, uncollapsed. Ordinary
   * typed-in multiple spaces never surface this (the general argument evaluator's own space
   * compression collapses them before {@code rest()} even runs), but backslash-escaped spaces
   * bypass that and reveal it: {@code rest(a\ \ b\ \ \ c)} -- a two-space run, then a three-space
   * run -- keeps that trailing three-space run intact in the remainder, unlike the fully-collapsed
   * single-space result you'd get from ordinary unescaped input (oracle-verified; NOTE: don't
   * "simplify" the literal multi-space example strings in this comment -- javadoc reflow/spotless
   * silently collapses embedded whitespace runs in prose, which previously turned this into a
   * self-contradictory "is X, not X" sentence). For a non-space {@code sep} there's no
   * pre-compression step at all, so leftover consecutive {@code sep} chars past the first one stay
   * in the remainder verbatim (e.g. {@code rest(a--b,-)} is {@code "-b"}, not {@code "b"}). See
   * {@link #splitFirst}.
   */
  @MushFunction(name = "rest")
  public static Value rest(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("REST", args);
    if (args.isEmpty()) {
      return Value.of("");
    }
    String list = args.get(0).asString();
    char sep = sepArg(args, 1);
    return Value.of(splitFirst(list, sep)[1]);
  }

  /**
   * Mirrors functions.c's {@code trim_space_sep} + {@code split_token} pair exactly: trims
   * leading/trailing separator runs (space separator only -- a no-op for any other {@code sep}),
   * then splits off just the first element and the separator run immediately following it, leaving
   * every later interior run in the remainder untouched. Returns a 2-element array: {@code
   * [firstElement, remainder]}, both {@code ""} for an empty (post-trim) {@code list}.
   */
  private static String[] splitFirst(String list, char sep) {
    String trimmed = sep == ' ' ? list.trim() : list;
    if (trimmed.isEmpty()) {
      return new String[] {"", ""};
    }
    int cut = trimmed.indexOf(sep);
    if (cut < 0) {
      return new String[] {trimmed, ""};
    }
    String first = trimmed.substring(0, cut);
    int remainderStart = cut + 1;
    if (sep == ' ') {
      while (remainderStart < trimmed.length() && trimmed.charAt(remainderStart) == ' ') {
        remainderStart++;
      }
    }
    return new String[] {first, trimmed.substring(remainderStart)};
  }

  /**
   * {@code match(list, pattern[, sep])}. Splits {@code list} on {@code sep} (default space, see
   * {@link BuiltinSupport#parseFillChar}) the same way {@link #words}/{@link #first} do (reusing
   * {@link BuiltinSupport#splitCompressed}/{@link BuiltinSupport#splitLiteral} -- functions.c's
   * {@code fun_match} calls {@code split_token} per element, which, unlike {@code next_token}, does
   * collapse each token cleanly), then returns the 1-based index of the first element
   * wildcard-matching {@code pattern} (see {@link WildcardMatcher#matches}, same matcher {@code
   * switch()} uses), or {@code "0"} if none match.
   *
   * <p>Unlike {@code words}/{@code first}/{@code rest}, an empty (post-trim) {@code list} is
   * <b>not</b> zero elements to check -- functions.c's matching loop is a {@code do}/{@code while}
   * that always runs at least once, so an empty list still gets checked as a single empty-string
   * token (oracle-verified: {@code match(,*)} is {@code "1"}, not {@code "0"}, since {@code *}
   * matches the empty string).
   */
  @MushFunction(name = "match", minArgs = 2, maxArgs = 3)
  public static Value match(ExecutionContext ctx, List<Value> args) {
    String list = args.get(0).asString();
    String pattern = args.get(1).asString();
    char sep = sepArg(args, 2);
    String[] elements = splitList(list, sep);
    if (elements.length == 0) {
      elements = new String[] {""};
    }
    for (int i = 0; i < elements.length; i++) {
      if (WildcardMatcher.matches(pattern, elements[i])) {
        return Value.ofInt(i + 1);
      }
    }
    return Value.of("0");
  }

  /**
   * {@code extract(list, first, len[, sep])}. {@code first}/{@code len} are {@code
   * atoi()}-truncated (lenient, like {@link StringFunctions#left}/{@link
   * StringFunctions#right}/{@link StringFunctions#mid}); {@code first < 1} or {@code len < 1}
   * silently returns {@code ""} (not an error). Otherwise returns the {@code len} elements of
   * {@code list} (split on {@code sep}, default space) starting at the {@code first} one (1-based)
   * -- clamped, not an error, if fewer than {@code len} elements remain (oracle-verified: {@code
   * extract(a b c,2,5)} is {@code "b c"}).
   *
   * <p><b>Not</b> a slice of {@link BuiltinSupport#splitCompressed}/{@link
   * BuiltinSupport#splitLiteral} rejoined -- functions.c's {@code fun_extract} only ever calls
   * {@code next_token} (never {@code split_token}) while walking to the start/end of the requested
   * range, and {@code next_token} never mutates the buffer it walks; it's used purely to *locate*
   * offsets. So the result is a raw substring of the (leading/trailing-trimmed) list from the start
   * of element {@code first} through just before element {@code first + len}, with everything in
   * between -- including interior multi-separator runs -- preserved verbatim, regardless of {@code
   * sep}. Oracle-verified the same way {@link #rest}'s equivalent quirk was: ordinary typed-in
   * multiple spaces never surface this (general-argument-evaluator pre-compression collapses them
   * first), but backslash-escaped spaces do -- {@code extract(a\ \ b\ \ \ c,1,3)} returns both
   * interior runs untouched, not collapsed. Don't "simplify" this back into a split-and-rejoin
   * implementation. See {@link #advanceToken}.
   */
  @MushFunction(name = "extract", minArgs = 3, maxArgs = 4)
  public static Value extract(ExecutionContext ctx, List<Value> args) {
    String list = args.get(0).asString();
    long first = args.get(1).atoi();
    long len = args.get(2).atoi();
    char sep = sepArg(args, 3);
    if (first < 1 || len < 1) {
      return Value.of("");
    }
    String trimmed = sep == ' ' ? list.trim() : list;
    if (trimmed.isEmpty()) {
      return Value.of("");
    }
    int offset = 0;
    for (long i = 1; i < first; i++) {
      offset = advanceToken(trimmed, offset, sep);
      if (offset < 0) {
        return Value.of("");
      }
    }
    if (offset >= trimmed.length()) {
      return Value.of("");
    }
    int startOffset = offset;
    int cur = offset;
    long remaining = len - 1;
    while (remaining > 0) {
      int next = advanceToken(trimmed, cur, sep);
      if (next < 0) {
        break;
      }
      cur = next;
      remaining--;
    }
    int endOffset;
    if (remaining == 0) {
      int sepIndex = trimmed.indexOf(sep, cur);
      endOffset = sepIndex < 0 ? trimmed.length() : sepIndex;
    } else {
      endOffset = trimmed.length();
    }
    return Value.of(trimmed.substring(startOffset, endOffset));
  }

  /**
   * Mirrors functions.c's {@code next_token} exactly, but as an index into {@code s} rather than a
   * pointer: finds {@code sep} at or after {@code pos}, and returns one past it -- skipping any
   * further consecutive {@code sep} chars from there too, but only for the space separator (like
   * {@code next_token}, and unlike {@code split_token}/{@link #splitFirst}, never writes into
   * {@code s} -- it only locates a boundary). Returns {@code -1} if {@code sep} doesn't occur at or
   * after {@code pos} (no more tokens).
   */
  private static int advanceToken(String s, int pos, char sep) {
    int idx = s.indexOf(sep, pos);
    if (idx < 0) {
      return -1;
    }
    int next = idx + 1;
    if (sep == ' ') {
      while (next < s.length() && s.charAt(next) == ' ') {
        next++;
      }
    }
    return next;
  }

  /**
   * {@code index(list, sep, first, len)}. Always exactly 4 args (oracle-verified {@code "#-1
   * FUNCTION (INDEX) EXPECTS 4 ARGUMENTS"} for both too few and too many -- a clean {@code minArgs
   * = maxArgs = 4} fit, unlike {@code before}/{@code after}). {@code sep}'s <b>first character</b>
   * is used as-is with no length validation -- unlike every other separator-taking function here, a
   * multi-char {@code sep} is <b>not</b> an error, it silently uses just the first character
   * (oracle-verified {@code index(a|b|c,xy,1,1)}); an empty {@code sep} silently defaults to space.
   * {@code first}/{@code len} are {@code atoi()}-lenient, like {@link #extract}; {@code first < 1},
   * {@code len < 1}, or an empty {@code list} all return {@code ""}.
   *
   * <p>Positions into the <b>original, untrimmed</b> {@code list} -- there's no {@code
   * trim_space_sep} step at all here, unlike every other list-splitting function so far. Walking to
   * the start of element {@code first} uses <b>raw</b> {@code indexOf} occurrences of the separator
   * char -- no compression/skip-ahead over consecutive occurrences, even when the separator is a
   * space (a different, simpler walk than {@link #advanceToken}'s). From that offset, though,
   * literal space characters are <b>unconditionally</b> skipped, regardless of what {@code sep} is
   * -- oracle-verified {@code index(a|\ \ \ b,|,2,1)} is {@code "b"}, not the three raw spaces plus
   * {@code "b"}. Walking forward {@code len} more separator occurrences to find the end boundary is
   * the same raw walk; if all {@code len} are found, trailing spaces immediately before that cut
   * point are also stripped (oracle-verified {@code index(a\ \ \ |b,|,1,1)} is {@code "a"}) --
   * <b>but</b> if the walk runs off the end before finding {@code len} occurrences, the result is
   * the raw, untrimmed remainder to the end of the string (asymmetric with the success case --
   * confirmed by the C source's control flow, which only reaches the trailing-strip code inside the
   * "found it" branch; don't "fix" this asymmetry, it's real).
   */
  @MushFunction(name = "index", minArgs = 4, maxArgs = 4)
  public static Value index(ExecutionContext ctx, List<Value> args) {
    String list = args.get(0).asString();
    String sepArg = args.get(1).asString();
    char sep = sepArg.isEmpty() ? ' ' : sepArg.charAt(0);
    long first = args.get(2).atoi();
    long len = args.get(3).atoi();
    if (first < 1 || len < 1 || list.isEmpty()) {
      return Value.of("");
    }

    int pos = 0;
    long skip = first - 1;
    while (skip > 0) {
      int idx = list.indexOf(sep, pos);
      if (idx < 0) {
        return Value.of("");
      }
      pos = idx + 1;
      skip--;
    }
    while (pos < list.length() && list.charAt(pos) == ' ') {
      pos++;
    }
    if (pos >= list.length()) {
      return Value.of("");
    }

    int startOffset = pos;
    int p = startOffset;
    long remaining = len;
    int cutIndex = -1;
    while (remaining > 0) {
      int idx = list.indexOf(sep, p);
      if (idx < 0) {
        break;
      }
      remaining--;
      if (remaining == 0) {
        cutIndex = idx;
      } else {
        p = idx + 1;
      }
    }
    if (remaining == 0) {
      int end = cutIndex;
      while (end > startOffset && list.charAt(end - 1) == ' ') {
        end--;
      }
      return Value.of(list.substring(startOffset, end));
    }
    return Value.of(list.substring(startOffset));
  }

  /**
   * {@code revwords(list[,sep])}. Reverses the element order of {@code list} (split on {@code sep},
   * default space, see {@link BuiltinSupport#parseFillChar}), keeping each element's own characters
   * intact -- functions.c reverses the whole string then re-reverses each {@code split_token}-cut
   * word in place, which nets out to exactly that. Same arity shape as {@link #words}/{@link
   * #first}/{@link #rest}/{@link StringFunctions#before}/{@link StringFunctions#after} (see {@link
   * BuiltinSupport#checkOneOrTwoArgs}): zero args is {@code ""}, 1-2 is normal, 3+ errors {@code "1
   * OR 2 ARGUMENTS"}. Plain join with {@code sep} -- no {@code iter()}-style "separator only after
   * something's been written" nuance -- oracle-verified {@code revwords(a--b,-)} is {@code "b--a"},
   * i.e. {@code ["a","","b"]} reversed to {@code ["b","","a"]} rejoined with {@code -}.
   */
  @MushFunction(name = "revwords")
  public static Value revwords(ExecutionContext ctx, List<Value> args) {
    checkOneOrTwoArgs("REVWORDS", args);
    if (args.isEmpty()) {
      return Value.of("");
    }
    String list = args.get(0).asString();
    char sep = sepArg(args, 1);
    String[] elements = splitList(list, sep);
    StringBuilder result = new StringBuilder();
    for (int i = elements.length - 1; i >= 0; i--) {
      if (result.length() > 0) {
        result.append(sep);
      }
      result.append(elements[i]);
    }
    return Value.of(result.toString());
  }
}
