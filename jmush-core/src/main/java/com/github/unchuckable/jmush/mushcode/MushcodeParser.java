package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.mushcode.expressions.AnsiExpression;
import com.github.unchuckable.jmush.mushcode.expressions.ArgumentExpression;
import com.github.unchuckable.jmush.mushcode.expressions.AttributeExpression;
import com.github.unchuckable.jmush.mushcode.expressions.ConcatExpression;
import com.github.unchuckable.jmush.mushcode.expressions.ContextExpressions;
import com.github.unchuckable.jmush.mushcode.expressions.DynamicFunctionExpression;
import com.github.unchuckable.jmush.mushcode.expressions.FunctionExpression;
import com.github.unchuckable.jmush.mushcode.expressions.LoopExpressions;
import com.github.unchuckable.jmush.mushcode.expressions.MandatoryMatchExpression;
import com.github.unchuckable.jmush.mushcode.expressions.RawArgument;
import com.github.unchuckable.jmush.mushcode.expressions.RegisterExpression;
import com.github.unchuckable.jmush.mushcode.expressions.TraceExpression;
import com.github.unchuckable.jmush.mushcode.expressions.UppercaseFirstExpression;
import com.github.unchuckable.jmush.mushcode.expressions.VariableExpression;
import com.github.unchuckable.jmush.mushcode.functions.FunctionCallResolver;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns mushcode text into an {@link Expression} tree in one pass, ready to be evaluated any number
 * of times against different {@link ExecutionContext}s -- the parse-once/evaluate-many core of the
 * interpreter. Mirrors eval.c's {@code exec()} scanner: backslash escapes, {@code {...}} grouping,
 * {@code [...]} forced evaluation, {@code name(args)} function calls (resolved against a {@link
 * FunctionRegistry}, statically where the name is literal and at evaluation time where it comes
 * from a substitution), {@code %} and {@code #} substitutions, and space compression -- all
 * governed by {@link EvalFlags}. Each {@code parse} runs on its own scanner; the only state an
 * instance keeps is {@link #parseCached}'s cache, which isn't thread-safe -- share an instance only
 * within the single game thread.
 *
 * <p>Nesting ({@code [...]}, {@code {...}} and function arguments, each a recursive scan here as in
 * C's {@code exec()}) is cut off at {@link #MAX_NESTING_DEPTH}: past it those characters are plain
 * text. C has no such limit, but its input is LBUF-bounded and its stack holds that depth; Java's
 * thread stack, with bigger frames, doesn't (2600 nested {@code {} overflowed it). A deliberate
 * divergence (DESIGN.md), unreachable for any realistic softcode.
 */
public final class MushcodeParser {

  private final FunctionRegistry functionRegistry;
  private final FunctionCallResolver resolver;

  /** Production's {@code ANSI_SUBST_FIX}: {@code %c}/{@code %C} parse as {@code %x}/{@code %X}. */
  private final boolean ansiSubstFix;

  /** Production's {@code SAVE_INVOKER}: {@code %@} is {@code Database.invoker()}, not {@code @}. */
  private final boolean saveInvoker;

  /** What {@code ##} parses to: {@link LoopExpressions#TOKEN} except in {@link #parseBound}. */
  private final Expression loopToken;

  /**
   * In {@link #parseBound}'s parser: whether something parsed so far keeps or reads {@code ##} as
   * text, which a node can't stand for.
   */
  private boolean loopTokenNeededAsText;

  /** A parser for vanilla TinyMUSH's substitutions. */
  public MushcodeParser(FunctionRegistry functionRegistry) {
    this(functionRegistry, false, false, LoopExpressions.TOKEN);
  }

  /**
   * A parser for {@code config}'s substitutions -- the production patches that change them ({@code
   * ansi_subst_fix}, {@code save_invoker}) are parse-time choices. {@code functionRegistry} should
   * be the one for the same config ({@link FunctionRegistry#forConfig}).
   */
  public MushcodeParser(FunctionRegistry functionRegistry, MushConfig config) {
    this(
        functionRegistry,
        config.patchEnabled(ProductionPatch.ANSI_SUBST_FIX),
        config.patchEnabled(ProductionPatch.SAVE_INVOKER),
        LoopExpressions.TOKEN);
  }

  private MushcodeParser(
      FunctionRegistry functionRegistry,
      boolean ansiSubstFix,
      boolean saveInvoker,
      Expression loopToken) {
    this.functionRegistry = functionRegistry;
    this.resolver = new FunctionCallResolver(functionRegistry, this::parseArguments);
    this.ansiSubstFix = ansiSubstFix;
    this.saveInvoker = saveInvoker;
    this.loopToken = loopToken;
  }

  /** Parses {@code string} with the top-level command flags ({@link EvalFlags#DEFAULT}). */
  public Expression parse(String string) {
    return parse(string, EvalFlags.DEFAULT);
  }

  /** Parses {@code string} under the given eval flags. */
  public Expression parse(String string, EvalFlags flags) {
    return parse(string, flags, 0);
  }

  private Expression parse(String string, EvalFlags flags, int depth) {
    Expression parsed = new ParseRun(string, flags, depth).run();
    return flags.trace() ? new TraceExpression(string, parsed) : parsed;
  }

  /**
   * {@code text} evaluated in {@code frame} with {@code flags}, through {@link #parseCached} -- C's
   * {@code exec(..., frame's executor, ...)} on a text. For a {@code TRACE} executor, the traced
   * parse ({@link EvalFlags#trace}); otherwise the ordinary one, with no trace nodes.
   */
  public Value evaluate(ExecutionContext frame, String text, EvalFlags flags) {
    return parseCached(text, traced(frame, flags)).evaluateExpression(frame);
  }

  /** {@link #evaluate}, with the command's {@code %q} registers put back afterwards. */
  public Value evaluateKeepingRegisters(ExecutionContext frame, String text, EvalFlags flags) {
    CommandState state = frame.command();
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    try {
      return evaluate(frame, text, flags);
    } finally {
      state.restoreRegisters(saved);
    }
  }

  /**
   * {@link #evaluate} for a command's line or argument. Most are an object's action list and come
   * again, but typed lines and what {@code @dolist} puts together don't, and shouldn't push out the
   * ones that do: a text is parsed afresh the first time and kept from the second on.
   */
  public Value evaluateCommand(ExecutionContext frame, String text, EvalFlags flags) {
    EvalFlags effective = traced(frame, flags);
    ParseCache byText = cache.get(effective);
    Expression parsed = byText == null ? null : byText.get(text);
    if (parsed == null) {
      parsed = seenBefore(text) ? parseCached(text, effective) : parse(text, effective);
    }
    return parsed.evaluateExpression(frame);
  }

  /** {@link #seenBefore} remembers up to two to this many texts. */
  private static final int SEEN_BITS = 12;

  /** The hash of the last text in each slot, for {@link #seenBefore}; made on first use. */
  private int[] seen;

  /**
   * Whether {@code text} was asked about lately, as far as its hash tells: a wrong yes only caches
   * a text early.
   */
  private boolean seenBefore(String text) {
    if (seen == null) {
      seen = new int[1 << SEEN_BITS];
    }
    int hash = text.hashCode();
    int slot = (hash * 0x9E3779B9) >>> (Integer.SIZE - SEEN_BITS); // similar texts far apart
    boolean before = seen[slot] == hash;
    seen[slot] = hash;
    return before;
  }

  /**
   * {@link #evaluate}, parsed afresh: for one-off texts such as what {@code parse()} puts together.
   */
  public Value evaluateUncached(ExecutionContext frame, String text, EvalFlags flags) {
    return parse(text, traced(frame, flags)).evaluateExpression(frame);
  }

  private static EvalFlags traced(ExecutionContext frame, EvalFlags flags) {
    return frame.getExecutor().hasFlag(Flag.TRACE) ? flags.withTrace(true) : flags;
  }

  /**
   * How deep {@code [...]}, {@code {...}} and function arguments nest before the scanner stops
   * recursing and reads them as plain text (see the class javadoc). Each level costs a few stack
   * frames at parse time and again at evaluation time, so this keeps both well inside a default
   * thread stack even under {@code u()}'s nesting.
   */
  public static final int MAX_NESTING_DEPTH = 200;

  /** How many parsed attribute texts {@link #parseCached} keeps, per flag combination. */
  private static final int CACHE_SIZE = 4096;

  /**
   * How many characters of text {@link #parseCached} keeps, per flag combination: {@code s()} and
   * {@code subeval()} feed it user-built text, so an entry count alone would let it hold 4096
   * LBUF-sized texts (and their trees). Least recently used entries go first.
   */
  static final int CACHE_CHARS = 1 << 20;

  /** Texts longer than this aren't cached at all: one would push out too many others. */
  static final int MAX_CACHED_TEXT = CACHE_CHARS / 64;

  /**
   * One LRU map per flag combination, keyed by text: a lookup then allocates no key object (there
   * are only a handful of distinct {@code EvalFlags} in use).
   */
  private final Map<EvalFlags, ParseCache> cache = new HashMap<>();

  /** An LRU map bounded by entry count and by the total length of its keys. */
  private static final class ParseCache extends LinkedHashMap<String, Expression> {
    private static final long serialVersionUID = 1L;

    private long chars;

    ParseCache() {
      super(256, 0.75f, true);
    }

    void add(String text, Expression parsed) {
      if (put(text, parsed) == null) {
        chars += text.length();
      }
      while (chars > CACHE_CHARS) {
        chars -= pollFirstEntry().getKey().length();
      }
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, Expression> eldest) {
      if (size() > CACHE_SIZE) {
        chars -= eldest.getKey().length();
        return true;
      }
      return false;
    }
  }

  /** The functions names resolve against. */
  public FunctionRegistry functions() {
    return functionRegistry;
  }

  /**
   * Drops every cached parse -- after an {@code @function} definition, which can change how a text
   * parses (a name that was plain text becomes a call).
   */
  public void clearCache() {
    cache.clear();
  }

  /** How many parsed texts {@link #parseCached} holds. */
  public int cachedTexts() {
    return cache.values().stream().mapToInt(ParseCache::size).sum();
  }

  /** The total length of the texts {@link #parseCached} holds. */
  public long cachedChars() {
    return cache.values().stream().mapToLong(byText -> byText.chars).sum();
  }

  /** The total length of the texts {@link #parseCached} holds for {@code flags} (for tests). */
  long cachedChars(EvalFlags flags) {
    ParseCache byText = cache.get(flags);
    return byText == null ? 0 : byText.chars;
  }

  /**
   * {@link #parse(String, EvalFlags)} through a bounded, least-recently-used cache -- for attribute
   * text, which {@code u()} and friends evaluate over and over. Keyed by the text itself, so an
   * attribute write (which replaces the text) can never be served a stale parse; the cache is safe
   * to share because parsing is a pure function of text and flags. Bounded both by entry count and
   * by total text length ({@link #CACHE_CHARS}); a text over {@link #MAX_CACHED_TEXT} characters is
   * parsed every time. Not thread-safe, like the game state it serves (single game thread, see
   * DESIGN.md).
   */
  public Expression parseCached(String string, EvalFlags flags) {
    if (string.length() > MAX_CACHED_TEXT) {
      return parse(string, flags);
    }
    ParseCache byText = cache.get(flags);
    if (byText == null) {
      byText = new ParseCache();
      cache.put(flags, byText);
    }
    Expression cached = byText.get(string);
    if (cached == null) {
      cached = parse(string, flags);
      byText.add(string, cached);
    }
    return cached;
  }

  /**
   * {@code text} parsed once for many dbrefs: every {@code ##}, in nested loops too, is {@code
   * token}, and evaluating the result while {@code token} gives {@code #n} is the same as replacing
   * {@code ##} with {@code #n} in {@code text} ({@link StringUtils#replaceString}) and parsing
   * that. {@code null} where it might not be, and the caller has to replace the text:
   *
   * <ul>
   *   <li>a {@code %} or {@code \} could take (part of) the {@code ##}, or dropping a {@code \} or
   *       brace could make a new one;
   *   <li>a {@code rawArgs} function gets it as text ({@code lit(##)});
   *   <li>a function's name isn't known until evaluation, so neither is what it does with it;
   *   <li>the replaced text might not fit an LBUF.
   * </ul>
   */
  Expression parseBound(String text, EvalFlags flags, Expression token) {
    if (!canBind(text)) {
      return null;
    }
    MushcodeParser bound = new MushcodeParser(functionRegistry, ansiSubstFix, saveInvoker, token);
    Expression parsed = bound.parse(text, flags);
    return bound.loopTokenNeededAsText ? null : parsed;
  }

  /** The most characters a dbref has more than {@code ##}. */
  private static final int DBREF_GROWTH = "#2147483647".length() - "##".length();

  /** {@link #parseBound}'s conditions that show in the text itself. */
  private static boolean canBind(String text) {
    if (text.indexOf('\\') >= 0 || text.indexOf('{') >= 0) {
      return false;
    }
    int longest = text.length();
    for (int i = text.indexOf("##"); i >= 0; i = text.indexOf("##", i + 2)) {
      // %# and %q#: a substitution takes up to two characters, %_<name> all up to its >
      if ((i >= 1 && text.charAt(i - 1) == '%') || (i >= 2 && text.charAt(i - 2) == '%')) {
        return false;
      }
      int name = text.lastIndexOf("%_<", i);
      if (name >= 0 && text.indexOf('>', name) > i) {
        return false;
      }
      longest += DBREF_GROWTH;
    }
    return longest <= Lbuf.NESTED_EXEC_THRESHOLD;
  }

  /**
   * {@code eval.c}'s {@code NFARGS}: the most arguments a function call is split into. {@code
   * parse_arglist} stops comma-splitting at the last slot, which takes the whole remaining span,
   * commas included as literal text -- oracle-verified {@code cat(1,...,33)} ends {@code "29
   * 30,31,32,33"}. (A {@code catenateArgs} function is the same mechanism with a limit of 1.)
   */
  public static final int MAX_FUNCTION_ARGS = 30;

  /**
   * A function call's whole argument text {@code text} parsed as the arguments of {@code entry}'s
   * function (see {@link #arguments}); {@code depth} is the nesting depth of the call (see {@link
   * #MAX_NESTING_DEPTH}). The {@link FunctionCallResolver.ArgumentParser} {@link
   * DynamicFunctionExpression} reaches through its resolver, since it learns at evaluation time
   * which function -- and so which form -- a call needs.
   */
  private List<Expression> parseArguments(
      String text, FunctionRegistry.FunctionEntry entry, EvalFlags flags, int depth) {
    return arguments(text, 0, text.length(), entry, flags, depth);
  }

  /**
   * A call's argument span parsed in the form {@code entry}'s function takes it.
   *
   * <p>FN_NO_EVAL (lazy, e.g. switch()/ifelse()/iter()) functions don't inherit EV_FMAND into their
   * own arguments -- oracle-verified [switch(1,1,badname(1),2)] literal-falls-back to "badname(1)"
   * even directly inside [...], it never hard-errors -- unlike an ordinary eager function's
   * arguments (see MandatoryMatchException's javadoc). These functions decide for themselves, per
   * call, whether/when to evaluate each argument, so there's no single point to *localize* a
   * failure the way parseArgument does for eager functions -- fmand must just be off for them
   * entirely.
   *
   * <p>catenateArgs functions (functions.c's negative-nargs, e.g. lcstr()/strlen()) don't
   * comma-split their sole argument at all -- the whole span is one expression, commas included as
   * literal text. See @MushFunction#catenateArgs's javadoc. rawArgs functions get each argument as
   * a {@link RawArgument}.
   */
  private List<Expression> arguments(
      String string,
      int startIndex,
      int endIndex,
      FunctionRegistry.FunctionEntry entry,
      EvalFlags flags,
      int depth) {
    EvalFlags argumentFlags = entry.lazy() ? flags.withFmand(false) : flags;
    boolean lazy = entry.lazy();
    return entry.catenateArgs()
        ? List.of(
            argument(string, startIndex, endIndex, argumentFlags, entry.rawArgs(), lazy, depth))
        : getParameters(string, startIndex, endIndex, argumentFlags, entry.rawArgs(), lazy, depth);
  }

  /**
   * What every {@code FN_NO_EVAL} function evaluates its arguments with: {@code EV_STRIP |
   * EV_FCHECK | EV_EVAL}.
   */
  private static final EvalFlags LAZY_ARGUMENT_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  private static final EvalFlags LAZY_ARGUMENT_FLAGS_TRACED = LAZY_ARGUMENT_FLAGS.withTrace(true);

  /**
   * Splits a function call's argument span at top-level commas into at most {@link
   * #MAX_FUNCTION_ARGS} parsed arguments, each wrapped in a {@link RawArgument} carrying its {@link
   * #noEvalText} when {@code raw}.
   */
  private List<Expression> getParameters(
      String string,
      int startIndex,
      int endIndex,
      EvalFlags flags,
      boolean raw,
      boolean lazy,
      int depth) {
    List<Expression> parameters = new ArrayList<>();
    int currentIndex = startIndex;
    int nextIndex = StringUtils.parseTo(',', string, currentIndex, endIndex);
    while (nextIndex != -1 && parameters.size() < MAX_FUNCTION_ARGS - 1) {
      parameters.add(argument(string, currentIndex, nextIndex, flags, raw, lazy, depth));
      currentIndex = nextIndex + 1;
      nextIndex = StringUtils.parseTo(',', string, currentIndex, endIndex);
    }
    parameters.add(argument(string, currentIndex, endIndex, flags, raw, lazy, depth));
    return parameters;
  }

  /**
   * One argument. A lazy ({@code FN_NO_EVAL}) function's is parsed as C evaluates it: {@code
   * parse_arglist} hands the function {@link #noEvalText} (escapes gone, braces too where the
   * caller strips), and every such function evaluates that with {@code EV_STRIP | EV_FCHECK |
   * EV_EVAL} ({@link #LAZY_ARGUMENT_FLAGS}) -- so an escaped {@code \[ucstr(x)\]} and a braced
   * {@code {[ucstr(x)]}} switch() branch are both {@code X} (oracle-verified, {@code
   * noeval-escapes.json}).
   */
  private Expression argument(
      String string,
      int startIndex,
      int endIndex,
      EvalFlags flags,
      boolean raw,
      boolean lazy,
      int depth) {
    String text = string.substring(startIndex, endIndex);
    if (!lazy) {
      return parseArgument(text, flags, depth);
    }
    String noEval = noEvalText(text, flags);
    Expression parsed =
        parseArgument(
            noEval, flags.trace() ? LAZY_ARGUMENT_FLAGS_TRACED : LAZY_ARGUMENT_FLAGS, depth);
    if (raw && noEval.contains("##")) {
      loopTokenNeededAsText = true;
    }
    return raw ? new RawArgument(noEval, parsed) : parsed;
  }

  /**
   * The text C hands an {@code FN_NO_EVAL} function for one argument: {@code parse_to}'s pass over
   * it with {@code EV_STRIP_ESC} added -- backslash escapes lose their backslash ({@code %} escapes
   * stay), a {@code {...}} group loses its braces only with {@code EV_STRIP}, and with space
   * compression leading spaces go, inner runs collapse to one, and a trailing one goes.
   */
  public static String noEvalText(String s, EvalFlags flags) {
    boolean strip = flags.strip();
    boolean compress = flags.compressSpaces();
    if (unchangedByNoEval(s, strip, compress)) {
      return s;
    }
    StringBuilder out = new StringBuilder(s.length());
    int c = 0;
    int n = s.length();
    if (compress) {
      while (c < n && CLocale.isSpace(s.charAt(c))) {
        c++;
      }
    }
    boolean first = true;
    while (c < n) {
      char ch = s.charAt(c);
      if (ch == '\\' || ch == '%') {
        if (ch != '\\') {
          out.append(ch);
        }
        c++;
        if (c < n) {
          out.append(s.charAt(c++));
        }
        first = false;
      } else if (ch == '{') {
        int level = 1;
        if (!strip) {
          out.append(ch);
        }
        c++;
        while (c < n && level > 0) {
          char inner = s.charAt(c);
          if ((inner == '\\' || inner == '%') && c + 1 < n) {
            if (inner == '%') {
              out.append(inner);
            }
            c++;
          } else if (inner == '{') {
            level++;
          } else if (inner == '}') {
            level--;
          }
          if (level > 0) {
            out.append(s.charAt(c));
            c++;
          }
        }
        if (level == 0) {
          if (!strip) {
            out.append('}');
          }
          c++;
        }
        first = false;
      } else {
        if (ch == ' ' && compress) {
          if (first) {
            c++;
            continue;
          }
          if (c > 0 && s.charAt(c - 1) == ' ') {
            c++;
            continue;
          }
        } else if (ch != ' ') {
          first = false;
        }
        out.append(ch);
        c++;
      }
    }
    // parse_to_cleanup: a trailing (single, after compression) space goes
    if (compress && !first && n > 0 && s.charAt(n - 1) == ' ' && out.length() > 0) {
      out.setLength(out.length() - 1);
    }
    return out.toString();
  }

  /**
   * Whether {@link #noEvalText} would return {@code s} as it is: no backslash, no brace group to
   * strip and, with compression, no leading, trailing or doubled space -- the usual argument, which
   * then costs no copy.
   */
  private static boolean unchangedByNoEval(String s, boolean strip, boolean compress) {
    int n = s.length();
    if (compress && n > 0 && (CLocale.isSpace(s.charAt(0)) || s.charAt(n - 1) == ' ')) {
      return false;
    }
    char previous = 0;
    for (int i = 0; i < n; i++) {
      char c = s.charAt(i);
      if (c == '\\' || (strip && c == '{') || (compress && c == ' ' && previous == ' ')) {
        return false;
      }
      previous = c;
    }
    return true;
  }

  /**
   * Parses one function-call argument (or the catenated single-argument span), localizing a {@link
   * MandatoryMatchException} (an EV_FMAND name-resolution failure inside {@code [...]}) to just
   * this argument's {@link Value} instead of letting it unwind past sibling arguments and the whole
   * containing {@code [...]} block -- oracle-verified: {@code [cat(add(1,2),badname(3))]} evaluates
   * to {@code "3 #-1 FUNCTION (badname) NOT FOUND"} (add(1,2)'s result and cat()'s join survive),
   * not a whole-block failure. This is the parse-time half of that scoping; {@link
   * com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry}'s argument evaluation is the
   * eval-time half (for dynamically-resolved names, which can only fail at evaluation time).
   */
  private Expression parseArgument(String text, EvalFlags flags, int depth) {
    try {
      return parse(text, flags, depth);
    } catch (MandatoryMatchException e) {
      return Value.of(e.getMessage());
    }
  }

  /**
   * The scanner state for one {@link #parse(String, EvalFlags)} invocation -- the equivalent of one
   * {@code exec()} stack frame in {@code eval.c}. Nested constructs ({@code [...]}/{@code {...}}
   * groups, function arguments) each get their own {@code ParseRun} via a recursive {@code parse()}
   * call, which is what scopes the per-scan flags below ({@code nameBoundary}, {@code
   * functionCheckAvailable}) exactly like C locals in a recursive {@code exec()}.
   */
  private class ParseRun {

    private final String string;
    private final EvalFlags flags;

    /** How many scans enclose this one; at {@link #MAX_NESTING_DEPTH} it no longer recurses. */
    private final int depth;

    /** Completed sibling expressions of the tree level being built. */
    private final List<Expression> finishedExpressions = new ArrayList<>();

    /** The pending run of literal characters, flushed into {@link #finishedExpressions}. */
    private final StringBuilder builder = new StringBuilder();

    /**
     * Marks where the current function-name candidate starts within {@link #finishedExpressions} --
     * mirrors eval.c's "oldp": it only advances once a function call actually dispatches, so
     * literal text, substitutions, and forced-eval/{}-group output accumulated since the last
     * dispatched call are all still eligible to be re-read as the *next* function name (see {@link
     * #handleFunctionCall()}).
     */
    private int nameBoundary = 0;

    /**
     * EV_FCHECK is a one-shot flag per eval.c invocation: the *first* unescaped '(' encountered
     * (whose matching ')' is found) consumes it unconditionally -- whether that '(' turns out to
     * name a real function or not -- and every subsequent '(' at this scan level is permanently
     * literal until a fresh nested scan (a [...] block, a {...} block, or a function argument, each
     * of which is its own ParseRun) re-enables it. Oracle-verified: "add(1,2)add(3,4)" ->
     * "3add(3,4)", not "37" -- see eval.c:908 (no match found), :1012/:1086 (dispatch completed,
     * success or error), all of which do `eval &= ~EV_FCHECK` before falling through to plain
     * literal-character handling.
     */
    private boolean functionCheckAvailable;

    /**
     * eval.c initializes at_space = 1, so a leading space is treated as an immediate repeat and
     * fully suppressed (not just compressed to one) -- see eval.c:444.
     */
    private boolean lastWasSpace = true;

    /**
     * Tracks specifically "the last char appended was a backslash-escaped space" -- separate from
     * {@code lastWasSpace}, which must stay {@code false} for an escaped space so interior/leading
     * compression keeps treating it as non-compressible (oracle-verified, e.g. {@code rest(a\ \ b\
     * \ \ c)}). Needed only so {@link #finish} can replicate eval.c's {@code parse_to_cleanup}
     * trailing-deletion quirk precisely: that check runs on raw, not-yet-%- substituted source
     * text, so it sees a literal space for a resolved {@code \ } escape but *not* for a {@code %b}
     * substitution (also a literal, non-compressible space, but one that doesn't exist in the
     * source text at that point) -- oracle-verified {@code trim(%b%bhello%b%b,l)} keeps both
     * trailing {@code %b} spaces, while {@code cat(a\ ,b)} loses its one escaped space. Reset to
     * {@code false} by every branch except {@link #handleEscape}, which sets it based on whether
     * the escaped char was itself a space.
     */
    private boolean lastWasEscapedSpace = false;

    /**
     * eval.c's {@code ansi}: whether the last coded {@code %x} so far wasn't {@code %xn}. Decides
     * at parse time whether this scan ends with {@link AnsiExpression#RESET} -- the reset itself
     * checks {@code ansi_colors}, without which C never sets the flag.
     */
    private boolean ansiOpen = false;

    private int index = 0;

    private ParseRun(String string, EvalFlags flags, int depth) {
      this.string = string;
      this.flags = flags;
      this.depth = depth;
      this.functionCheckAvailable = flags.functionCheck() && depth < MAX_NESTING_DEPTH;
    }

    private Expression run() {
      while (index < string.length()) {
        char thisChar = string.charAt(index);

        if (thisChar == ' ') {
          lastWasEscapedSpace = false;
          if (flags.compressSpaces() && lastWasSpace) {
            index++;
            continue;
          }
          builder.append(' ');
          lastWasSpace = true;
          index++;
          continue;
        }
        lastWasSpace = false;
        lastWasEscapedSpace = false;

        switch (thisChar) {
          case '\\':
            handleEscape();
            break;
          case '{':
            handleLiteralGroup();
            break;
          case '[':
            handleForcedEval();
            break;
          case '(':
            handleFunctionCall();
            break;
          case '%':
            handleSubstitution();
            break;
          case '#':
            handleLoopToken();
            break;
          default:
            builder.append(thisChar);
        }
        index++;
      }
      return finish();
    }

    /** The backslash is dropped; the char after it is copied verbatim. */
    private void handleEscape() {
      index++;
      if (index < string.length()) {
        char escaped = string.charAt(index);
        builder.append(escaped);
        lastWasEscapedSpace = escaped == ' ';
      }
    }

    /**
     * Literal grouping: braces are kept in the output (unless EV_STRIP), contents still have
     * %-substitutions evaluated but not function calls (eval.c:552-582).
     */
    private void handleLiteralGroup() {
      if (depth >= MAX_NESTING_DEPTH) {
        builder.append('{');
        return;
      }
      int endIndex = StringUtils.parseTo('}', string, index + 1, string.length());
      if (endIndex == -1) {
        builder.append('{');
        return;
      }
      if (!flags.strip()) {
        builder.append('{');
      }
      flushBuilder();
      EvalFlags innerFlags = flags.withFunctionCheck(false).withStrip(false);
      finishedExpressions.add(parse(string.substring(index + 1, endIndex), innerFlags, depth + 1));
      if (!flags.strip()) {
        builder.append('}');
      }
      index = endIndex;
    }

    /**
     * Forced evaluation: function checking is always forced on inside [...], regardless of the
     * ambient flags (eval.c:527-551, "eval | EV_FCHECK | EV_FMAND").
     */
    private void handleForcedEval() {
      if (!flags.bracketEval() || depth >= MAX_NESTING_DEPTH) {
        // EV_NOFCHECK (or too deep): the bracket is plain text, and scanning carries on inside it
        builder.append('[');
        return;
      }
      int endIndex = StringUtils.parseTo(']', string, index + 1, string.length());
      if (endIndex == -1) {
        builder.append('[');
        return;
      }
      flushBuilder();
      EvalFlags innerFlags = flags.withFunctionCheck(true).withFmand(true);
      Expression inner;
      try {
        inner = parse(string.substring(index + 1, endIndex), innerFlags, depth + 1);
      } catch (MandatoryMatchException e) {
        // A statically-named call failed to resolve -- resolved eagerly here, at parse time,
        // discarding the rest of this [...] block's text (matches eval.c's alldone = 1).
        inner = Value.of(e.getMessage());
      }
      // Guards against a *dynamically*-named call inside failing later, at evaluation time --
      // see MandatoryMatchExpression's javadoc.
      finishedExpressions.add(new MandatoryMatchExpression(inner));
      index = endIndex;
    }

    private void handleFunctionCall() {
      if (!functionCheckAvailable) {
        builder.append('(');
        return;
      }
      int endIndex = StringUtils.parseTo(')', string, index + 1, string.length());
      if (endIndex == -1) {
        builder.append('(');
        return;
      }

      // The function-name candidate is everything accumulated since the last dispatched
      // call: pending finishedExpressions entries plus the current literal run.
      List<Expression> pendingName =
          new ArrayList<>(finishedExpressions.subList(nameBoundary, finishedExpressions.size()));
      if (builder.length() > 0) {
        pendingName.add(Value.of(builder.toString()));
      }
      boolean nameIsConstant = true;
      for (Expression piece : pendingName) {
        if (!piece.isConstant()) {
          nameIsConstant = false;
          break;
        }
      }

      if (nameIsConstant) {
        // Common/fast path: fold the (always context-independent, per isConstant()'s
        // contract) pieces to a literal string and resolve the function right now.
        StringBuilder nameBuilder = new StringBuilder();
        for (Expression piece : pendingName) {
          nameBuilder.append(piece.evaluateExpression(null).asString());
        }
        // EV_FMAND ([...] forced-eval): a failed match is a hard error, not a literal fallback --
        // thrown from resolve, at parse time for static names. Caught either by parseArgument
        // (localizing to just the enclosing argument, if this call is inside one --
        // oracle-verified [cat(add(1,2),badname(3))] keeps "3 " despite badname(3) failing) or,
        // if this is the [...] block's own top-level scan, by handleForcedEval.
        String name = FunctionCallResolver.functionName(nameBuilder, flags);
        FunctionRegistry.FunctionEntry entry = resolver.resolve(name, flags, "");
        if (entry == null) {
          builder.append('(');
          functionCheckAvailable = false;
          return;
        }
        List<Expression> parameters = arguments(string, index + 1, endIndex, entry, flags, depth);
        // The call's result replaces its name text (C writes it at oldp), including pieces that
        // came from a [...] or {...} group: [ad]d(1,2) is 3.
        finishedExpressions.subList(nameBoundary, finishedExpressions.size()).clear();
        builder.setLength(0);
        finishedExpressions.add(new FunctionExpression(name, entry.handlerFor(flags), parameters));
      } else {
        // The name depends on a substitution/function result -- defer name resolution (and the
        // invoke-vs-literal-fallback decision) to evaluation time (see DynamicFunctionExpression).
        // Arguments are eagerly comma-split here too (the common case -- most resolved names
        // won't catenate), but the raw span/flags are also retained so DynamicFunctionExpression
        // can parse the other forms (catenated, lazy, raw) once it knows which one it needs.
        loopTokenNeededAsText = true;
        finishedExpressions.subList(nameBoundary, finishedExpressions.size()).clear();
        builder.setLength(0);
        Expression nameExpression =
            pendingName.size() == 1 ? pendingName.get(0) : new ConcatExpression(pendingName);
        List<Expression> arguments =
            getParameters(string, index + 1, endIndex, flags, false, false, depth);
        String rawArguments = string.substring(index + 1, endIndex);
        finishedExpressions.add(
            new DynamicFunctionExpression(
                resolver, nameExpression, arguments, rawArguments, flags, depth, ansiOpen));
      }
      index = endIndex;
      nameBoundary = finishedExpressions.size();
      functionCheckAvailable = false;
    }

    private void handleSubstitution() {
      index++;
      if (index == string.length()) {
        return;
      }
      char nextChar = string.charAt(index);
      boolean upper = CLocale.isUpper(nextChar);
      Expression substitution = null;
      switch (CLocale.toLower(nextChar)) {
        case '%':
          builder.append('%');
          break;
        case 'r':
          builder.append("\r\n");
          break;
        case 'b':
          builder.append(' ');
          break;
        case 't':
          builder.append('\t');
          break;
        case '#':
          substitution = ContextExpressions.ENACTOR_REF;
          break;
        case 'n':
          substitution = ContextExpressions.ENACTOR_NAME;
          break;
        case 's':
          substitution = ContextExpressions.SUBJECTIVE;
          break;
        case 'o':
          substitution = ContextExpressions.OBJECTIVE;
          break;
        case 'p':
          substitution = ContextExpressions.POSSESSIVE;
          break;
        case 'a':
          substitution = ContextExpressions.ABSOLUTE_POSSESSIVE;
          break;
        case '!':
          substitution = ContextExpressions.EXECUTOR_REF;
          break;
        case '0', '1', '2', '3', '4', '5', '6', '7', '8', '9':
          substitution = ArgumentExpression.of(nextChar - '0');
          break;
        case 'q':
          // the char after 'q'/'v' is always consumed if present, even when it isn't a
          // valid digit/letter -- a documented eval.c misfeature (oracle-verified: e.g.
          // "a%qzb" -> "ab", not "azb")
          if (index + 1 < string.length()) {
            char registerChar = string.charAt(index + 1);
            index++;
            if (CLocale.isDigit(registerChar)) {
              substitution = new RegisterExpression(registerChar - '0');
            }
          }
          break;
        case 'v':
          if (index + 1 < string.length()) {
            char attributeLetter = CLocale.toUpper(string.charAt(index + 1));
            index++;
            if (attributeLetter >= 'A' && attributeLetter <= 'Z') {
              substitution = new AttributeExpression(BuiltinAttributes.variable(attributeLetter));
            }
          }
          break;
        case '_':
          substitution = parseVariableSubstitution();
          break;
        case 'x':
          handleAnsi(upper);
          break;
        case 'l':
          substitution = ContextExpressions.ENACTOR_LOCATION;
          break;
        case '|':
          substitution = ContextExpressions.PIPE_OUTPUT;
          break;
        case 'c':
          // vanilla: the current command; production's ANSI_SUBST_FIX makes it a color
          if (ansiSubstFix) {
            handleAnsi(upper);
          } else {
            substitution = ContextExpressions.CURRENT_COMMAND;
          }
          break;
        case '@':
          // vanilla: an unknown substitution, the character itself
          if (saveInvoker) {
            substitution = ContextExpressions.INVOKER_REF;
          } else {
            builder.append(nextChar);
          }
          break;
        default:
          // unimplemented substitution -- copy the character verbatim, matching
          // eval.c's default case, until the corresponding gap is closed
          builder.append(nextChar);
      }
      if (substitution != null) {
        if (upper) {
          substitution = new UppercaseFirstExpression(substitution);
        }
        flushBuilder();
        finishedExpressions.add(substitution);
      }
    }

    /**
     * {@code %x<letter>} (and {@code %c<letter>} with {@code ANSI_SUBST_FIX}), on the {@code x}.
     */
    private void handleAnsi(boolean upper) {
      // without a letter C backs up and the x is taken as the end of the text: nothing
      if (index + 1 < string.length()) {
        index++;
        char letter = string.charAt(index);
        if (Ansi.sequence(letter) != null) {
          ansiOpen = letter != 'n';
        }
        flushBuilder();
        finishedExpressions.add(AnsiExpression.of(letter, upper));
      }
    }

    /**
     * {@code %_x}/{@code %_<name>} with {@link #index} on the {@code _} (eval.c's {@code case
     * '_'}): a single alphanumeric character names the variable, any other character after the
     * {@code _} is swallowed (like {@code %q}'s); {@code <name>} is taken up to the {@code >} as
     * written, lowercased, uninterpreted -- without a closing {@code >} only the {@code <} is
     * swallowed and scanning resumes after it.
     */
    private Expression parseVariableSubstitution() {
      if (index + 1 >= string.length()) {
        return null;
      }
      char c = string.charAt(index + 1);
      index++;
      if (c != '<') {
        return CLocale.isAlnum(c)
            ? new VariableExpression(String.valueOf(CLocale.toLower(c)))
            : null;
      }
      int close = string.indexOf('>', index + 1);
      if (close < 0) {
        return null;
      }
      String name = CLocale.toLower(string.substring(index + 1, close));
      index = close;
      return new VariableExpression(name);
    }

    /**
     * {@code ##}/{@code #@}/{@code #!} -- {@code iter()}'s loop-element/index/depth tokens
     * (eval.c:1088-1117). These aren't {@code %}-prefixed, so they need their own tokenizer case; a
     * bare {@code #} not followed by one of the three recognized chars is just a literal {@code #}
     * -- the next char is left untouched for the main loop to process normally next, matching
     * {@code %}'s existing peek-and-fall-through style.
     */
    private void handleLoopToken() {
      if (index + 1 < string.length()) {
        Expression substitution =
            switch (string.charAt(index + 1)) {
              case '#' -> loopToken;
              case '@' -> LoopExpressions.INDEX;
              case '!' -> LoopExpressions.DEPTH;
              case '$' -> LoopExpressions.SWITCH_TOKEN;
              default -> null;
            };
        if (substitution != null) {
          index++;
          flushBuilder();
          finishedExpressions.add(substitution);
          return;
        }
      }
      builder.append('#');
    }

    private Expression finish() {
      // eval.c:1123-1131 -- if the string ended on a space eligible for compression, that
      // trailing space is deleted entirely (not merely compressed to one). Also fires for a
      // trailing backslash-escaped space (lastWasEscapedSpace), matching eval.c's parse_to_cleanup
      // -- oracle-verified cat(a\ \ \ ,b) loses exactly one of the three escaped spaces -- but NOT
      // for a %b-produced trailing space, which stays escape-protected the same way an escaped
      // space is protected from interior compression (oracle-verified trim(%b%bhello%b%b,l) keeps
      // both trailing %b spaces). See lastWasEscapedSpace's javadoc for why these differ.
      if (flags.compressSpaces() && (lastWasSpace || lastWasEscapedSpace) && builder.length() > 0) {
        builder.setLength(builder.length() - 1);
      }
      // eval.c:1133-1140: a color the text left open is closed after the space deletion
      if (ansiOpen) {
        flushBuilder();
        finishedExpressions.add(AnsiExpression.RESET);
      }

      if (finishedExpressions.isEmpty()) {
        return Value.of(builder.toString());
      }
      if (builder.length() > 0) {
        finishedExpressions.add(Value.of(builder.toString()));
      }
      if (finishedExpressions.size() == 1) {
        return finishedExpressions.get(0);
      }
      ConcatExpression concat = new ConcatExpression(finishedExpressions);
      // Constant folding: with every piece constant (literal text, and [...] groups of it), the
      // result is the same on every evaluation -- computed once here, through the concat's own
      // LBUF cut rules, under isConstant()'s null-context contract.
      return concat.isConstant() ? concat.evaluateExpression(null) : concat;
    }

    private void flushBuilder() {
      if (builder.length() > 0) {
        finishedExpressions.add(Value.of(builder.toString()));
        builder.setLength(0);
      }
    }
  }
}
