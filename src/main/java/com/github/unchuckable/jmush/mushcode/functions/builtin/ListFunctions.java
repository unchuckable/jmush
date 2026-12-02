package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.LBUF_SIZE_MINUS_ONE;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkOneOrTwoArgs;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseOutputSeparator;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitList;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitToken;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.Token;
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
    String trimmed = trimSpaceSep(list, sep);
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
    String trimmed = trimSpaceSep(list, sep);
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
    if (list.length() > LBUF_SIZE_MINUS_ONE) {
      list = list.substring(0, (int) LBUF_SIZE_MINUS_ONE); // C cuts the input to what fits
    }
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

  /**
   * {@code last(list[,sep])}. Everything after the last {@code sep} of the ({@link
   * BuiltinSupport#trimSpaceSep}-trimmed) list, or the whole list if there's none. Zero arguments
   * is {@code ""} before C's own 1-2 range check, so the arity is checked in the body.
   */
  @MushFunction(name = "last")
  public static Value last(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("LAST", args, 1, 2);
    char sep = sepArg(args, 1);
    String s = trimSpaceSep(args.get(0).asString(), sep);
    return Value.of(s.substring(s.lastIndexOf(sep) + 1));
  }

  /** {@code ldelete(list, pos[, sep])}: see {@link #itemFunction}. */
  @MushFunction(name = "ldelete", minArgs = 2, maxArgs = 3)
  public static Value ldelete(ExecutionContext ctx, List<Value> args) {
    return Value.of(
        itemFunction(
            args.get(0).asString(), args.get(1).atoi(), null, sepArg(args, 2), ItemOp.DELETE));
  }

  /** {@code replace(list, pos, word[, sep])}: see {@link #itemFunction}. */
  @MushFunction(name = "replace", minArgs = 3, maxArgs = 4)
  public static Value replace(ExecutionContext ctx, List<Value> args) {
    return Value.of(
        itemFunction(
            args.get(0).asString(),
            args.get(1).atoi(),
            args.get(2).asString(),
            sepArg(args, 3),
            ItemOp.REPLACE));
  }

  /** {@code insert(list, pos, word[, sep])}: see {@link #itemFunction}. */
  @MushFunction(name = "insert", minArgs = 3, maxArgs = 4)
  public static Value insert(ExecutionContext ctx, List<Value> args) {
    return Value.of(
        itemFunction(
            args.get(0).asString(),
            args.get(1).atoi(),
            args.get(2).asString(),
            sepArg(args, 3),
            ItemOp.INSERT));
  }

  private enum ItemOp {
    DELETE,
    REPLACE,
    INSERT
  }

  /**
   * Port of {@code functions.c}'s {@code do_itemfuns}, shared by {@code ldelete}/{@code
   * replace}/{@code insert}. The list is cut into <em>before</em> (elements {@code 1..pos-1}, a raw
   * substring -- interior separator runs kept, like {@link #extract}), <em>target</em> (element
   * {@code pos}) and <em>after</em> (the raw rest), then reassembled. An empty list yields {@code
   * ""} (except {@code insert} at position 1, which may append to it); {@code pos < 1}, or a
   * position past the end, returns the list unchanged -- except that {@code insert} may land
   * exactly one past the last element, appending. {@code null} for <em>before</em>/<em>after</em>
   * is C's {@code NULL} pointer, distinct from an empty piece.
   */
  private static String itemFunction(String str, int pos, String word, char sep, ItemOp op) {
    boolean insert = op == ItemOp.INSERT;
    if (str.isEmpty() && !(insert && pos == 1)) {
      return "";
    }
    if (pos < 1) {
      return str;
    }
    String before = null;
    String target = null;
    String after = null;
    if (pos == 1) {
      if (!str.isEmpty()) {
        String t = trimSpaceSep(str, sep);
        Token token = splitToken(t, 0, sep);
        target = t.substring(token.start(), token.end());
        after = token.next() < 0 ? null : t.substring(token.next());
      }
    } else {
      String t = trimSpaceSep(str, sep);
      int cursor = 0;
      for (int ct = pos; ct > 2 && cursor >= 0; ct--) {
        cursor = advanceToken(t, cursor, sep);
      }
      boolean overrun = cursor < 0;
      if (!overrun) {
        Token token = splitToken(t, cursor, sep);
        before = t.substring(0, token.end());
        cursor = token.next();
      }
      if (!(cursor >= 0 || (insert && !overrun))) {
        return str;
      }
      if (cursor >= 0) {
        Token token = splitToken(t, cursor, sep);
        target = t.substring(token.start(), token.end());
        after = token.next() < 0 ? null : t.substring(token.next());
      }
    }

    StringBuilder out = new StringBuilder();
    switch (op) {
      case DELETE:
        if (before != null) {
          appendSafeStr(out, before);
          if (after != null) {
            appendSafeChar(out, sep);
          }
        }
        if (after != null) {
          appendSafeStr(out, after);
        }
        break;
      case REPLACE:
        if (before != null) {
          appendSafeStr(out, before);
          appendSafeChar(out, sep);
        }
        appendSafeStr(out, word);
        if (after != null) {
          appendSafeChar(out, sep);
          appendSafeStr(out, after);
        }
        break;
      case INSERT:
        if (before != null) {
          appendSafeStr(out, before);
          appendSafeChar(out, sep);
        }
        appendSafeStr(out, word);
        if (target != null) {
          appendSafeChar(out, sep);
          appendSafeStr(out, target);
        }
        if (after != null) {
          appendSafeChar(out, sep);
          appendSafeStr(out, after);
        }
        break;
    }
    return out.toString();
  }

  /**
   * {@code remove(list, word[, sep])}. Drops the first element exactly equal to {@code word}. The
   * list is split <em>without</em> trimming (unlike most list functions), and {@code word} must not
   * itself contain {@code sep}.
   */
  @MushFunction(name = "remove", minArgs = 2, maxArgs = 3)
  public static Value remove(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String word = args.get(1).asString();
    if (word.indexOf(sep) >= 0) {
      return Value.of("#-1 CAN ONLY DELETE ONE ELEMENT");
    }
    StringBuilder out = new StringBuilder();
    boolean found = false;
    boolean first = true;
    for (String token : splitTokens(args.get(0).asString(), sep)) {
      if (found || !token.equals(word)) {
        if (!first) {
          appendSafeChar(out, sep);
        }
        appendSafeStr(out, token);
        first = false;
      } else {
        found = true;
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code member(list, word[, sep])}. 1-based position of the first element exactly
   * (case-sensitively) equal to {@code word}, or {@code 0}. An empty list is one empty element (see
   * {@link BuiltinSupport#splitTokens}).
   */
  @MushFunction(name = "member", minArgs = 2, maxArgs = 3)
  public static Value member(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String word = args.get(1).asString();
    List<String> tokens = splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep);
    return Value.ofInt(tokens.indexOf(word) + 1);
  }

  /**
   * {@code grab(list, pattern[, sep])}. The first element wildcard-matching {@code pattern} (see
   * {@link WildcardMatcher}), or {@code ""}.
   */
  @MushFunction(name = "grab", minArgs = 2, maxArgs = 3)
  public static Value grab(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String pattern = args.get(1).asString();
    for (String token : splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep)) {
      if (WildcardMatcher.matches(pattern, token)) {
        return Value.of(token);
      }
    }
    return Value.of("");
  }

  /**
   * {@code wordpos(list, charpos[, sep])}. Which element (1-based) the character at 1-based {@code
   * charpos} of the <em>untrimmed</em> list falls in: a separator belongs to the element after it,
   * and a position in trailing trimmed-off spaces is one past the last element. A {@code charpos}
   * outside the string is {@code #-1} (C's {@code safe_nothing}).
   */
  @MushFunction(name = "wordpos", minArgs = 2, maxArgs = 3)
  public static Value wordpos(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String list = args.get(0).asString();
    int charpos = args.get(1).atoi();
    if (charpos < 1 || charpos > list.length()) {
      return Value.of("#-1"); // C safe_nothing
    }
    int target = charpos - 1;
    int offset = 0;
    if (sep == ' ') {
      while (offset < list.length() && list.charAt(offset) == ' ') {
        offset++;
      }
    }
    String t = trimSpaceSep(list, sep);
    int i = 1;
    int cursor = 0;
    while (true) {
      Token token = splitToken(t, cursor, sep);
      if (target < offset + token.end()) {
        return Value.ofInt(i);
      }
      i++;
      if (token.next() < 0) {
        return Value.ofInt(i);
      }
      cursor = token.next();
    }
  }

  /**
   * {@code elements(list, positions[, sep[, osep]])}. The elements at the space-separated, 1-based,
   * {@code atoi()}-lenient {@code positions} (out-of-range ones skipped), joined with {@code osep}
   * (default: {@code sep}; see {@link BuiltinSupport#parseOutputSeparator}). The separator goes in
   * only once something has been written, so empty elements at the front don't produce leading
   * separators. C reads at most {@code LBUF_SIZE / 2} elements.
   */
  @MushFunction(name = "elements", minArgs = 2, maxArgs = 4)
  public static Value elements(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    List<String> words = splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep);
    int count = Math.min(words.size(), MAX_LIST_ELEMENTS);
    StringBuilder out = new StringBuilder();
    for (String position : splitTokens(trimSpaceSep(args.get(1).asString(), ' '), ' ')) {
      int cur = Value.of(position).atoi() - 1;
      if (cur >= 0 && cur < count) {
        if (out.length() > 0) {
          appendSafeSep(out, osep);
        }
        appendSafeStr(out, words.get(cur));
      }
    }
    return Value.of(out.toString());
  }

  /** {@code list2arr}'s array bound in C ({@code LBUF_SIZE / 2}). */
  private static final int MAX_LIST_ELEMENTS = 4000;

  /**
   * {@code splice(list1, list2, word[, sep[, osep]])}. Element-wise: where {@code list1}'s element
   * equals {@code word}, take {@code list2}'s element instead. Both lists must have the same number
   * of elements, and {@code word} must be at most one. The element counts come from the trimmed
   * lists, but the walk itself splits them untrimmed, as C does.
   */
  @MushFunction(name = "splice", minArgs = 3, maxArgs = 5)
  public static Value splice(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 3);
    String osep = osepArg(args, 4, String.valueOf(sep));
    String list1 = args.get(0).asString();
    String list2 = args.get(1).asString();
    String word = args.get(2).asString();
    if (splitList(word, sep).length > 1) {
      return Value.of("#-1 TOO MANY WORDS");
    }
    int words = splitList(list1, sep).length;
    if (words != splitList(list2, sep).length) {
      return Value.of("#-1 NUMBER OF WORDS MUST BE EQUAL");
    }
    List<String> p = splitTokens(list1, sep);
    List<String> q = splitTokens(list2, sep);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < words && i < p.size() && i < q.size(); i++) {
      if (out.length() > 0) {
        appendSafeSep(out, osep);
      }
      appendSafeStr(out, p.get(i).equals(word) ? q.get(i) : p.get(i));
    }
    return Value.of(out.toString());
  }

  /**
   * {@code lnum(n)} is {@code 0..n-1}; {@code lnum(from, to[, osep])} counts from {@code from} to
   * {@code to} inclusive, in either direction. Output stops at the LBUF limit (C {@code safe_str}'s
   * overflow return; see {@link BuiltinSupport#appendSafeStr}). Zero arguments is {@code ""} before
   * the 1-3 range check.
   *
   * <p>Overflow follows the oracle binary, not the C abstract machine: the {@code int} loop counter
   * keeps counting past {@code INT_MAX}/{@code INT_MIN} instead of wrapping, and a bound of exactly
   * {@code INT_MAX}/{@code INT_MIN} never stops the loop (signed overflow is undefined, and gcc
   * compiled {@code i <= INT_MAX} as always true). Oracle-verified {@code
   * lnum(2147483646,2147483647)} runs on through {@code 2147483648, 2147483649, ...} until LBUF
   * fills. A production binary built with a different compiler could differ here.
   */
  @MushFunction(name = "lnum")
  public static Value lnum(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("LNUM", args, 1, 3);
    String osep = args.size() > 2 ? parseOutputSeparator(args.get(2)) : " ";
    int bot;
    int top;
    if (args.size() >= 2) {
      bot = args.get(0).atoi();
      top = args.get(1).atoi();
    } else {
      bot = 0;
      top = args.get(0).atoi();
      if (top < 1) {
        return Value.of("");
      }
      top--;
    }
    if (top == bot) {
      return Value.ofInt(bot);
    }
    StringBuilder out = new StringBuilder();
    boolean over = false;
    if (top > bot) {
      boolean unbounded = top == Integer.MAX_VALUE;
      for (long i = bot; (unbounded || i <= top) && !over; i++) {
        over = appendNumber(out, osep, i);
      }
    } else {
      boolean unbounded = top == Integer.MIN_VALUE;
      for (long i = bot; (unbounded || i >= top) && !over; i--) {
        over = appendNumber(out, osep, i);
      }
    }
    return Value.of(out.toString());
  }

  private static boolean appendNumber(StringBuilder out, String osep, long n) {
    if (out.length() > 0) {
      appendSafeSep(out, osep);
    }
    return appendSafeStr(out, Long.toString(n));
  }

  /**
   * {@code squish(str[, sep])}. Collapses every run of {@code sep} to a single one -- no trimming,
   * so a leading or trailing run stays as one separator. Zero arguments is {@code ""} before the
   * 1-2 range check.
   */
  @MushFunction(name = "squish")
  public static Value squish(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("SQUISH", args, 1, 2);
    char sep = sepArg(args, 1);
    String s = args.get(0).asString();
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != sep || out.length() == 0 || out.charAt(out.length() - 1) != sep) {
        out.append(c);
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code ladd(list[, sep])}: the {@code aton()} sum of the elements. An empty list is one empty
   * element, so it sums to {@code 0}.
   */
  @MushFunction(name = "ladd", minArgs = 1, maxArgs = 2)
  public static Value ladd(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    double sum = 0;
    for (String token : splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep)) {
      sum += Value.of(token).aton();
    }
    return Value.ofDouble(sum);
  }

  /** {@code lmax(list[, sep])}: the {@code aton()} maximum of the elements ({@code 0} if empty). */
  @MushFunction(name = "lmax", minArgs = 1, maxArgs = 2)
  public static Value lmax(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    List<String> tokens = splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep);
    double max = Value.of(tokens.get(0)).aton();
    for (int i = 1; i < tokens.size(); i++) {
      double val = Value.of(tokens.get(i)).aton();
      if (max < val) {
        max = val;
      }
    }
    return Value.ofDouble(max);
  }

  /** {@code lmin(list[, sep])}: see {@link #lmax}. */
  @MushFunction(name = "lmin", minArgs = 1, maxArgs = 2)
  public static Value lmin(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    List<String> tokens = splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep);
    double min = Value.of(tokens.get(0)).aton();
    for (int i = 1; i < tokens.size(); i++) {
      double val = Value.of(tokens.get(i)).aton();
      if (min > val) {
        min = val;
      }
    }
    return Value.ofDouble(min);
  }

  /**
   * {@code land(list[, sep])}: {@code 1} if every element is a non-zero {@code atoi()} (so {@code
   * 0.5} and {@code abc} are false, like {@code and()}); an empty list is false.
   */
  @MushFunction(name = "land", minArgs = 1, maxArgs = 2)
  public static Value land(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    for (String token : splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep)) {
      if (Value.of(token).atoi() == 0) {
        return Value.ofInt(0);
      }
    }
    return Value.ofInt(1);
  }

  /** {@code lor(list[, sep])}: {@code 1} if any element is a non-zero {@code atoi()}. */
  @MushFunction(name = "lor", minArgs = 1, maxArgs = 2)
  public static Value lor(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    for (String token : splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep)) {
      if (Value.of(token).atoi() != 0) {
        return Value.ofInt(1);
      }
    }
    return Value.ofInt(0);
  }

  /**
   * {@code matchall(list, pattern[, sep[, osep]])}: the space-separated 1-based positions of every
   * element wildcard-matching {@code pattern}. Unlike other {@code osep} functions, a missing
   * {@code osep} defaults to a space, not to {@code sep}.
   */
  @MushFunction(name = "matchall", minArgs = 2, maxArgs = 4)
  public static Value matchall(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, " ");
    String pattern = args.get(1).asString();
    StringBuilder out = new StringBuilder();
    int wcount = 1;
    for (String token : splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep)) {
      if (WildcardMatcher.matches(pattern, token)) {
        if (out.length() > 0) {
          appendSafeSep(out, osep);
        }
        appendSafeStr(out, Integer.toString(wcount));
      }
      wcount++;
    }
    return Value.of(out.toString());
  }
}
