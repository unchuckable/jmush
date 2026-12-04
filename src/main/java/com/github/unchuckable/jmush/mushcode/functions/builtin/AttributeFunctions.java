package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.MushFunction.ArityMessage.TOO_FEW_ARGUMENTS;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.list2arr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseFillChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Attribute functions: reading ({@code get}, {@code xget}, {@code lattr}, {@code v}) and evaluating
 * attribute text -- {@code u}/{@code ulocal}, {@code eval}/{@code get_eval}, the list functions
 * {@code map}/{@code filter}/{@code filterbool}/{@code fold}/{@code foreach}/{@code while}/{@code
 * step}/{@code mix}/{@code munge}/{@code sortby}, and the lazy {@code default}/{@code
 * edefault}/{@code udefault}, each with C's executor/enactor/{@code %0}-{@code %9} frame and eval
 * flags. All read as the <em>executor</em> ({@code player} in C), with {@code
 * model.AttributeAccess}'s permission checks and {@code model.ObjectMatching}'s object lookup.
 */
public final class AttributeFunctions {

  private static final Value NO_MATCH = Value.of(MushErrors.NO_MATCH);

  /** C's {@code SBUF_SIZE} minus the terminating NUL: the longest small-buffer string. */
  private static final int SBUF_LIMIT = Lbuf.SBUF_SIZE - 1;

  /** C's {@code NUM_ENV_VARS}: the arguments {@code %0}-{@code %9} a frame can hold. */
  private static final int NUM_ENV_VARS = 10;

  private AttributeFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * An {@code obj/attr} reference resolved the way {@code parse_attrib} does: the object, and the
   * attribute with its inherited value -- both {@code null} if the name doesn't resolve or the
   * viewer can't see it ({@code See_attr}), which C then reads as {@code ""}.
   */
  record Target(MushObject thing, AttributeDefinition attribute, Resolved resolved) {}

  /**
   * {@code parse_attrib}: splits at the first {@code /}, matches the object ({@code
   * parse_thing_slash}, quietly), and looks the attribute up by name. {@code null} if there's no
   * {@code /} or the object doesn't match (C's {@code #-1 NO MATCH}).
   *
   * <p>On every {@code u()}/{@code get()}, so it creates no throwaway objects beyond the result:
   * the usual {@code #n}/{@code me} object part is matched in place, without a substring.
   */
  static Target parseAttrib(ExecutionContext ctx, String spec) {
    int slash = spec.indexOf('/');
    if (slash < 0) {
      return null;
    }
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.shortcut(db, player, spec, 0, slash);
    if (thing == null) {
      thing = ObjectMatching.match(ctx, player, spec.substring(0, slash));
      if (thing == null) {
        return null;
      }
    }
    AttributeDefinition attribute = db.attributes().lookup(spec.substring(slash + 1));
    if (attribute == null) {
      return new Target(thing, null, null);
    }
    Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
    if (!AttributeAccess.seeAttr(
        ctx, player, thing, attribute, resolved.owner(), resolved.flags())) {
      return new Target(thing, null, null);
    }
    return new Target(thing, attribute, resolved);
  }

  /**
   * {@code get(obj/attr)}: the attribute's text, inherited, if the executor may read it. An
   * unmatched object (or no {@code /}) is {@code #-1 NO MATCH}; an unknown or invisible attribute
   * is {@code ""} (C's {@code parse_attrib} drops it before any permission message, so lock
   * attributes -- never visible to {@code See_attr} -- always read as {@code ""}); a visible one
   * that can't be read from here is {@code check_read_perms}' message ({@code #-1 TOO FAR AWAY TO
   * SEE} for a remote {@code Desc}).
   */
  // Deliberate divergence: C's fun_get fetches the value before check_read_perms, and when that
  // check runs a zone ControlLock with an attr/value key, the lock's own attribute fetch clobbers
  // the held buffer, so C returns "" for a readable value. jmush returns the value.
  @MushFunction(name = "get")
  public static Value get(ExecutionContext ctx, Value spec) {
    return read(ctx, spec.asString(), false);
  }

  /** {@code xget(obj, attr)}: {@code get(obj/attr)}, but {@code ""} if either part is empty. */
  @MushFunction(name = "xget")
  public static Value xget(ExecutionContext ctx, Value object, Value attribute) {
    if (object.asString().isEmpty() || attribute.asString().isEmpty()) {
      return Value.of("");
    }
    return read(ctx, object.asString() + "/" + attribute.asString(), false);
  }

  /**
   * {@code get}/{@code get_eval}: {@link #parseAttrib}, then {@code check_read_perms}; the text, or
   * with {@code evaluate} its {@link #evaluateAsGetEval} result.
   */
  private static Value read(ExecutionContext ctx, String spec, boolean evaluate) {
    Target target = parseAttrib(ctx, spec);
    if (target == null) {
      return NO_MATCH;
    }
    if (target.attribute() == null) {
      return Value.of("");
    }
    Value denied = readDenied(ctx, target);
    if (denied != null) {
      return denied;
    }
    if (!evaluate) {
      return Value.of(target.resolved().text());
    }
    recordInvoker(ctx);
    return evaluateAsGetEval(ctx, target);
  }

  /**
   * {@code lattr(obj[/pattern])}: the names of {@code obj}'s own attributes (not inherited ones)
   * that the executor can see and that match the wildcard {@code pattern} (default {@code *},
   * case-insensitive), space-separated, in the object's attribute order (C's per-object list: first
   * set first). A remote {@code Desc} is left out unless the executor can examine {@code obj}
   * ({@code find_wild_attrs}' locality rule). An unmatched object is {@code #-1 NO MATCH} ({@code
   * lattr_oldstyle} off); no matching attributes is {@code ""}.
   */
  @MushFunction(name = "lattr")
  public static Value lattr(ExecutionContext ctx, Value spec) {
    return listAttributes(ctx, spec, 0, 0);
  }

  /**
   * {@code lattr()}'s list, from the {@code start}th match (0-based) and at most {@code max} of
   * them (0: no limit, negative: none) -- production's {@code lattrlimit()} slices it, {@code
   * lattr()} doesn't.
   */
  static Value listAttributes(ExecutionContext ctx, Value spec, int start, int max) {
    String text = spec.asString();
    int slash = text.indexOf('/');
    String objectName = slash < 0 ? text : text.substring(0, slash);
    String pattern = slash < 0 ? "*" : text.substring(slash + 1);
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.match(ctx, player, objectName);
    if (thing == null) {
      return db.config().lattrOldstyle() ? Value.of("") : NO_MATCH;
    }
    StringBuilder out = new StringBuilder();
    List<AttributeDefinition> found = wildAttributes(ctx, thing, pattern);
    int end =
        max > 0
            ? (int) Math.min((long) start + max, found.size())
            : max == 0 ? found.size() : start;
    for (int i = start; i < end; i++) {
      if (out.length() > 0) {
        appendSafeChar(out, ' ');
      }
      appendSafeStr(out, found.get(i).name());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code find_wild_attrs} (no parents, no locks): {@code thing}'s own attributes, in its order,
   * that the executor may see ({@code See_attr}) and whose names match {@code pattern} (wildcards,
   * case-insensitive). A remote {@code Desc} only if the executor can examine {@code thing} or is
   * near it ({@code read_remote_desc} off). Shared by {@code lattr()} and {@code grep()}.
   */
  static List<AttributeDefinition> wildAttributes(
      ExecutionContext ctx, MushObject thing, String pattern) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    List<AttributeDefinition> found = new ArrayList<>();
    for (AttributeDefinition attribute : thing.getAttributes().keySet()) {
      if (db.attributes().lookup(attribute.name()) != attribute) {
        continue; // a deleted definition: atr_num finds nothing
      }
      Resolved resolved = AttributeAccess.get(thing, attribute);
      boolean ok =
          AttributeAccess.seeAttr(
              ctx, player, thing, attribute, resolved.owner(), resolved.flags());
      if (ok
          && attribute == BuiltinAttributes.DESC
          && !db.config().readRemoteDesc()
          && !AttributeAccess.examinable(ctx, player, thing)
          && !Locations.nearby(player, thing)) {
        ok = false;
      }
      if (ok && WildcardMatcher.matches(pattern, attribute.name())) {
        found.add(attribute);
      }
    }
    return found;
  }

  // --- evaluating attribute text: u() and friends ---

  /** {@code EV_FCHECK | EV_EVAL}: how {@code u()} evaluates attribute text. */
  private static final EvalFlags UFUN_FLAGS = EvalFlags.DEFAULT;

  /**
   * {@code EV_STRIP | EV_FCHECK | EV_EVAL}: {@code map}/{@code filter}/{@code fold}/{@code
   * foreach}.
   */
  private static final EvalFlags LIST_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  /**
   * {@code EV_FIGNORE | EV_EVAL} ({@code EV_FIGNORE} is 0): no function check at all, so {@code
   * name(args)} stays literal text and only {@code [...]} and substitutions evaluate -- {@code
   * get_eval}, two-argument {@code eval}, {@code edefault}.
   */
  private static final EvalFlags GET_EVAL_FLAGS = EvalFlags.FIGNORE;

  /**
   * {@code do_ufun}'s lookup, shared by {@code u}/{@code map}/{@code filter}/...: {@code obj/attr}
   * via {@code parse_attrib} (an unknown or invisible attribute finds nothing), or -- when that
   * doesn't parse (no {@code /}, or no such object) -- the whole argument as an attribute name on
   * the executor itself. {@code null} if nothing is found.
   */
  private static Target findCode(ExecutionContext ctx, String spec) {
    Target target = parseAttrib(ctx, spec);
    if (target != null) {
      return target.attribute() == null ? null : target;
    }
    Database db = ctx.database();
    MushObject thing = ctx.getExecutor();
    AttributeDefinition attribute = db.attributes().lookup(spec);
    if (attribute == null) {
      return null;
    }
    return new Target(thing, attribute, AttributeAccess.getInherited(db, thing, attribute));
  }

  /**
   * {@code findCode}, then the {@code map}/{@code filter} gate: non-empty and {@code See_attr}.
   * {@code null} otherwise.
   */
  private static Target findVisibleCode(ExecutionContext ctx, String spec) {
    Target code = findCode(ctx, spec);
    if (code == null
        || code.resolved().isEmpty()
        || !AttributeAccess.seeAttr(
            ctx,
            ctx.getExecutor(),
            code.thing(),
            code.attribute(),
            code.resolved().owner(),
            code.resolved().flags())) {
      return null;
    }
    return code;
  }

  private static Value evaluate(
      ExecutionContext ctx, String text, EvalFlags flags, ExecutionContext frame) {
    return ctx.parser().parseCached(text, flags).evaluateExpression(frame);
  }

  /**
   * How the list functions ({@code map}/{@code filter}/{@code fold}/{@code while}/...) evaluate
   * their attribute: {@link #LIST_FLAGS}, as the executor itself, with {@code args} as {@code
   * %0}-{@code %9}.
   */
  private static Value evaluateAsExecutor(ExecutionContext ctx, String text, List<Value> args) {
    return evaluate(ctx, text, LIST_FLAGS, ctx.withFrame(ctx.getExecutor(), args));
  }

  /**
   * How {@code get_eval}/{@code edefault} evaluate a readable attribute: {@link #GET_EVAL_FLAGS},
   * with the attribute's object as the executor, the caller's executor as the enactor, and no
   * arguments.
   */
  private static Value evaluateAsGetEval(ExecutionContext ctx, Target target) {
    return evaluate(
        ctx,
        target.resolved().text(),
        GET_EVAL_FLAGS,
        ctx.withFrame(target.thing(), ctx.getExecutor(), List.of()));
  }

  /**
   * {@code check_read_perms} on a found attribute: {@code null} if the executor may read it, else
   * C's message.
   */
  private static Value readDenied(ExecutionContext ctx, Target target) {
    ReadCheck check =
        AttributeAccess.checkRead(
            ctx, ctx.getExecutor(), target.thing(), target.attribute(), target.resolved());
    return check == ReadCheck.ALLOWED ? null : Value.of(check.message());
  }

  /**
   * {@code u(obj/attr, args...)}: evaluates the attribute with {@code obj} as the executor, the
   * enactor unchanged, and {@code args} as {@code %0}-{@code %9}. Registers are shared with the
   * caller ({@link #ulocal} doesn't). Nothing found, or empty, is {@code ""}; unreadable is {@code
   * check_read_perms}' message.
   */
  @MushFunction(name = "u", minArgs = 1, arityMessage = TOO_FEW_ARGUMENTS)
  public static Value u(ExecutionContext ctx, List<Value> args) {
    return ufun(ctx, args);
  }

  /** {@code ulocal(...)}: {@link #u}, with {@code %q0}-{@code %q9} restored afterwards. */
  @MushFunction(name = "ulocal", minArgs = 1, arityMessage = TOO_FEW_ARGUMENTS)
  public static Value ulocal(ExecutionContext ctx, List<Value> args) {
    CommandState state = ctx.command();
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    try {
      return ufun(ctx, args);
    } finally {
      state.restoreRegisters(saved);
    }
  }

  /**
   * {@code u()}'s body. {@link #callAttribute} is the same with another executor, kept separate so
   * {@code u()}'s hot path stays one method (a shared helper with a branch measurably slowed {@code
   * EvalBenchmark.ufunByName} under C2).
   */
  private static Value ufun(ExecutionContext ctx, List<Value> args) {
    Target code = findCode(ctx, args.get(0).asString());
    if (code == null || code.resolved().isEmpty()) {
      return Value.of("");
    }
    Value denied = readDenied(ctx, code);
    if (denied != null) {
      return denied;
    }
    recordInvoker(ctx);
    return evaluate(
        ctx,
        code.resolved().text(),
        UFUN_FLAGS,
        ctx.withFrame(code.thing(), args.subList(1, args.size())));
  }

  /**
   * Production's {@code SAVE_INVOKER}: {@code u()}, {@code ulocal()}, {@code eval(obj,attr)} and
   * {@code get_eval()} record their caller as {@code %@} once they've found an attribute they may
   * read, before evaluating it -- and nothing restores it (production-verified; {@code edefault()},
   * {@code udefault()}, {@code map()} and the other attribute-driven functions don't).
   */
  private static void recordInvoker(ExecutionContext ctx) {
    Database db = ctx.database();
    if (db.config().patchEnabled(ProductionPatch.SAVE_INVOKER)) {
      db.setInvoker(ctx.getExecutor().getDbRef());
    }
  }

  /**
   * {@link #ufun} evaluated as {@code as} instead of the attribute's object, and without recording
   * {@code %@} -- production's {@code obju()}: the attribute {@code spec} names, found and
   * read-checked as the executor, evaluated with {@code args} as {@code %0}-{@code %9}.
   */
  static Value callAttribute(ExecutionContext ctx, String spec, MushObject as, List<Value> args) {
    Target code = findCode(ctx, spec);
    if (code == null || code.resolved().isEmpty()) {
      return Value.of("");
    }
    Value denied = readDenied(ctx, code);
    if (denied != null) {
      return denied;
    }
    return evaluate(ctx, code.resolved().text(), UFUN_FLAGS, ctx.withFrame(as, args));
  }

  /**
   * {@code v(name)}: a name of two or more characters starting with a letter is an attribute on the
   * executor (inherited, {@code See_attr}-checked, else {@code ""}); anything else is the
   * substitution {@code %name} -- {@code v(0)} is {@code %0}, {@code v(N)} is {@code %N} -- with
   * {@code %name} cut to C's 63-character sbuf ({@code strlen(v(0[repeat(x,100)]))} is 61,
   * oracle-verified).
   */
  @MushFunction(name = "v")
  public static Value v(ExecutionContext ctx, Value name) {
    String text = name.asString();
    if (text.length() >= 2 && CLocale.isAlpha(text.charAt(0))) {
      Database db = ctx.database();
      MushObject player = ctx.getExecutor();
      AttributeDefinition attribute = db.attributes().lookup(text);
      if (attribute == null) {
        return Value.of("");
      }
      Resolved resolved = AttributeAccess.getInherited(db, player, attribute);
      boolean visible =
          AttributeAccess.seeAttr(
              ctx, player, player, attribute, resolved.owner(), resolved.flags());
      return Value.of(visible ? resolved.text() : "");
    }
    // C builds "%<name>" in an sbuf (safe_sb_str), so it's cut to 63 characters
    String substitution = "%" + text.substring(0, Math.min(text.length(), SBUF_LIMIT - 1));
    return evaluate(ctx, substitution, EvalFlags.FIGNORE, ctx);
  }

  /**
   * {@code eval(str)} evaluates {@code str} again (it was already evaluated once as an argument);
   * {@code eval(obj, attr)} is {@link #getEval} on {@code obj/attr}, but {@code ""} if either is
   * empty.
   */
  @MushFunction(name = "eval", minArgs = 1, maxArgs = 2)
  public static Value eval(ExecutionContext ctx, List<Value> args) {
    if (args.size() == 1) {
      return evaluate(ctx, args.get(0).asString(), UFUN_FLAGS, ctx);
    }
    if (args.get(0).asString().isEmpty() || args.get(1).asString().isEmpty()) {
      return Value.of("");
    }
    return getEval(ctx, Value.of(args.get(0).asString() + "/" + args.get(1).asString()));
  }

  /**
   * {@code get_eval(obj/attr)}: like {@link #get}, then evaluates the text with {@code obj} as the
   * executor and the caller's executor as the <em>enactor</em>, without a function check ({@link
   * EvalFlags#FIGNORE}) and without arguments.
   */
  @MushFunction(name = "get_eval")
  public static Value getEval(ExecutionContext ctx, Value spec) {
    return read(ctx, spec.asString(), true);
  }

  /**
   * {@code map(attr, list[, sep[, osep]])}: evaluates {@code attr} once per element (as {@code
   * %0}), as the executor itself, joining with {@code osep} (default {@code sep}) -- a separator
   * goes in only once something has been written. Stops at the invocation limit.
   */
  @MushFunction(name = "map", minArgs = 2, maxArgs = 4)
  public static Value map(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    if (args.get(1).asString().isEmpty()) {
      return Value.of("");
    }
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    StringBuilder out = new StringBuilder();
    for (String element : list2arr(args.get(1).asString(), sep)) {
      if (ctx.command().invocationLimitReached()) {
        break;
      }
      if (out.length() > 0) {
        appendSafeSep(out, osep);
      }
      String result =
          evaluateAsExecutor(ctx, code.resolved().text(), List.of(Value.of(element))).asString();
      appendSafeStr(out, result);
    }
    return Value.of(out.toString());
  }

  /**
   * {@code filter(attr, list[, sep[, osep]])}: the elements for which {@code attr} (with the
   * element as {@code %0}) yields a result <em>starting with</em> {@code 1}. {@code filterbool}
   * uses {@code xlate()} truthiness instead.
   */
  @MushFunction(name = "filter", minArgs = 2, maxArgs = 4)
  public static Value filter(ExecutionContext ctx, List<Value> args) {
    return handleFilter(ctx, args, false);
  }

  /** {@code filterbool(attr, list[, sep[, osep]])}: see {@link #filter}. */
  @MushFunction(name = "filterbool", minArgs = 2, maxArgs = 4)
  public static Value filterbool(ExecutionContext ctx, List<Value> args) {
    return handleFilter(ctx, args, true);
  }

  private static Value handleFilter(ExecutionContext ctx, List<Value> args, boolean bool) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    StringBuilder out = new StringBuilder();
    for (String element : list2arr(args.get(1).asString(), sep)) {
      Value result = evaluateAsExecutor(ctx, code.resolved().text(), List.of(Value.of(element)));
      boolean keep = bool ? result.isTruthy() : result.asString().startsWith("1");
      if (keep) {
        if (out.length() > 0) {
          appendSafeSep(out, osep);
        }
        appendSafeStr(out, element);
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code fold(attr, list[, base[, sep]])}: evaluates {@code attr} with {@code %0} the running
   * result (initially {@code base}, or else the first element) and {@code %1} the next element,
   * left to right. The list isn't trimmed first, and an empty list still evaluates once. Stops at
   * the invocation limit.
   */
  @MushFunction(name = "fold", minArgs = 2, maxArgs = 4)
  public static Value fold(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 3);
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    String text = code.resolved().text();
    List<String> tokens = splitTokens(args.get(1).asString(), sep);
    int next = 0;
    Value first;
    Value second;
    if (args.size() >= 3) {
      first = args.get(2);
      second = Value.of(tokens.get(next++));
    } else {
      first = Value.of(tokens.get(next++));
      second = next < tokens.size() ? Value.of(tokens.get(next++)) : Value.of("");
    }
    Value result = evaluateAsExecutor(ctx, text, List.of(first, second));
    while (next < tokens.size() && !ctx.command().invocationLimitReached()) {
      Value element = Value.of(tokens.get(next++));
      result = evaluateAsExecutor(ctx, text, List.of(result, element));
    }
    return result;
  }

  /**
   * {@code while(evalattr, condattr, list, stop[, sep[, osep]])}: {@link #map}-like over {@code
   * list}, evaluating {@code evalattr} with the element as {@code %0} -- as the executor, not the
   * attribute's object -- until {@code condattr} (with the same {@code %0}) yields exactly {@code
   * stop}; that element's result is still included. When both attributes have the same text, the
   * result itself is compared. Stops at the invocation limit.
   */
  @MushFunction(name = "while", minArgs = 4, maxArgs = 6)
  public static Value whileFunction(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 4);
    String osep = osepArg(args, 5, String.valueOf(sep));
    if (args.get(2).asString().isEmpty()) {
      return Value.of("");
    }
    Target body = findVisibleCode(ctx, args.get(0).asString());
    if (body == null) {
      return Value.of("");
    }
    Target condition = findVisibleCode(ctx, args.get(1).asString());
    if (condition == null) {
      return Value.of("");
    }
    String bodyText = body.resolved().text();
    String conditionText = condition.resolved().text();
    boolean same = bodyText.equals(conditionText);
    String stop = args.get(3).asString();
    StringBuilder out = new StringBuilder();
    for (String element : list2arr(args.get(2).asString(), sep)) {
      if (ctx.command().invocationLimitReached()) {
        break;
      }
      if (out.length() > 0) {
        appendSafeSep(out, osep);
      }
      List<Value> frameArgs = List.of(Value.of(element));
      String result = evaluateAsExecutor(ctx, bodyText, frameArgs).asString();
      appendSafeStr(out, result);
      String verdict = same ? result : evaluateAsExecutor(ctx, conditionText, frameArgs).asString();
      if (verdict.equals(stop)) {
        break;
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code step(attr, list, n[, sep[, osep]])}: evaluates {@code attr} (as the executor) on {@code
   * list} {@code n} elements at a time, as {@code %0}-{@code %(n-1)} -- the last group may be
   * short. {@code n} must be 1-10 ("Illegal step size." to the executor, and nothing, otherwise).
   */
  @MushFunction(name = "step", minArgs = 3, maxArgs = 5)
  public static Value step(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 3);
    String osep = osepArg(args, 4, String.valueOf(sep));
    int size = args.get(2).atoi();
    if (size < 1 || size > 10) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), "Illegal step size.");
      return Value.of("");
    }
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    String text = code.resolved().text();
    List<String> tokens = list2arr(args.get(1).asString(), sep);
    StringBuilder out = new StringBuilder();
    for (int next = 0; next < tokens.size() && !ctx.command().invocationLimitReached(); ) {
      if (out.length() > 0) {
        appendSafeSep(out, osep);
      }
      List<Value> group = new ArrayList<>(size);
      for (int i = 0; i < size && next < tokens.size(); i++) {
        group.add(Value.of(tokens.get(next++)));
      }
      appendSafeStr(out, evaluateAsExecutor(ctx, text, group).asString());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code mix(attr, list1, list2[, ..., list10][, sep])}: evaluates {@code attr} (as the executor)
   * once per position, with the lists' elements there as {@code %0}, {@code %1}, ... -- a shorter
   * list gives {@code ""} past its end. With more than two lists the last argument is always the
   * separator, which also joins the results.
   */
  @MushFunction(name = "mix", minArgs = 3, maxArgs = 12)
  public static Value mix(ExecutionContext ctx, List<Value> args) {
    char sep = args.size() < 4 ? ' ' : parseFillChar(args.get(args.size() - 1), ' ');
    int lists = args.size() < 4 ? args.size() - 1 : args.size() - 2;
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    List<List<String>> columns = new ArrayList<>(lists);
    int words = 0;
    for (int i = 1; i <= lists; i++) {
      String trimmed = trimSpaceSep(args.get(i).asString(), sep);
      List<String> tokens = trimmed.isEmpty() ? List.of() : splitTokens(trimmed, sep);
      columns.add(tokens);
      words = Math.max(words, tokens.size());
    }
    String text = code.resolved().text();
    StringBuilder out = new StringBuilder();
    for (int w = 0; w < words && !ctx.command().invocationLimitReached(); w++) {
      List<Value> row = new ArrayList<>(lists);
      for (List<String> column : columns) {
        row.add(Value.of(w < column.size() ? column.get(w) : ""));
      }
      if (out.length() > 0) {
        appendSafeChar(out, sep);
      }
      appendSafeStr(out, evaluateAsExecutor(ctx, text, row).asString());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code munge(attr, list1, list2[, sep[, osep]])}: evaluates {@code attr} (as the executor) with
   * all of {@code list1} as {@code %0}, then reads its result as a reordering of {@code list1} and
   * returns {@code list2}'s elements in that order (each {@code list1} element used at most once;
   * result elements not in {@code list1} are dropped). {@code #-1 LISTS MUST BE OF EQUAL SIZE}
   * otherwise. No attribute name at all is {@code ""}, before any argument check.
   */
  @MushFunction(name = "munge")
  public static Value munge(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      return Value.of("");
    }
    checkArgRange("MUNGE", args, 3, 5);
    char sep = sepArg(args, 3);
    String osep = osepArg(args, 4, String.valueOf(sep));
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    List<String> first = list2arr(args.get(1).asString(), sep);
    List<String> second = list2arr(args.get(2).asString(), sep);
    if (first.size() != second.size()) {
      return Value.of("#-1 LISTS MUST BE OF EQUAL SIZE");
    }
    String result =
        evaluateAsExecutor(ctx, code.resolved().text(), List.of(args.get(1))).asString();
    String[] keys = first.toArray(new String[0]);
    StringBuilder out = new StringBuilder();
    for (String wanted : list2arr(result, sep)) {
      for (int j = 0; j < keys.length; j++) {
        if (wanted.equals(keys[j])) {
          if (out.length() > 0) {
            appendSafeSep(out, osep);
          }
          appendSafeStr(out, second.get(j));
          keys[j] = ""; // C blanks a used element, so it can only match "" afterwards
          break;
        }
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code sortby(attr, list[, sep[, osep]])}: {@code list} sorted by {@code attr}, evaluated as
   * the attribute's object with two elements as {@code %0} and {@code %1}: negative means the first
   * goes first ({@code atoi} of the result). No attribute name at all is {@code ""}, before any
   * argument check.
   *
   * <p><b>Deliberate divergence:</b> C sorts with {@code sane_qsort}, which picks a random pivot,
   * so how it orders elements the comparison calls equal varies from run to run; jmush sorts stably
   * (equal elements keep their order). Like C's, the sort tolerates a comparison that isn't
   * consistent (it never fails, it just orders somehow), and a comparison past the invocation limit
   * counts as equal.
   */
  @MushFunction(name = "sortby")
  public static Value sortby(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      return Value.of("");
    }
    checkArgRange("SORTBY", args, 2, 4);
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    String text = code.resolved().text();
    String[] items = list2arr(args.get(1).asString(), sep).toArray(new String[0]);
    if (items.length > 1) {
      mergeSort(
          items,
          (a, b) -> {
            if (ctx.command().invocationLimitReached()) {
              return 0;
            }
            List<Value> pair = List.of(Value.of(a), Value.of(b));
            return evaluate(ctx, text, LIST_FLAGS, ctx.withFrame(code.thing(), pair)).atoi();
          });
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < items.length; i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      appendSafeStr(out, items[i]);
    }
    return Value.of(out.toString());
  }

  /**
   * A stable top-down merge sort that only ever asks "does the right one go first?" -- so an
   * inconsistent comparison can't make it fail (unlike {@link List#sort}, which may throw on one).
   */
  private static void mergeSort(String[] items, Comparator<String> order) {
    String[] buffer = new String[items.length];
    mergeSort(items, buffer, 0, items.length, order);
  }

  private static void mergeSort(
      String[] items, String[] buffer, int from, int to, Comparator<String> order) {
    if (to - from < 2) {
      return;
    }
    int mid = (from + to) >>> 1;
    mergeSort(items, buffer, from, mid, order);
    mergeSort(items, buffer, mid, to, order);
    int left = from;
    int right = mid;
    int k = from;
    while (left < mid && right < to) {
      buffer[k++] = order.compare(items[right], items[left]) < 0 ? items[right++] : items[left++];
    }
    while (left < mid) {
      buffer[k++] = items[left++];
    }
    while (right < to) {
      buffer[k++] = items[right++];
    }
    System.arraycopy(buffer, from, items, from, to - from);
  }

  /**
   * {@code foreach(attr, string[, start[, end]])}: evaluates {@code attr} once per character (as
   * {@code %0}) of the space-trimmed {@code string}, concatenating the results. With {@code start}
   * (and {@code end}) tokens, only characters between them are evaluated; the rest are copied
   * through, and the tokens themselves are dropped. Stops at the invocation limit.
   */
  @MushFunction(name = "foreach", minArgs = 2, maxArgs = 4)
  public static Value foreach(ExecutionContext ctx, List<Value> args) {
    Target code = findVisibleCode(ctx, args.get(0).asString());
    if (code == null) {
      return Value.of("");
    }
    String text = code.resolved().text();
    String s = trimSpaceSep(args.get(1).asString(), ' ');
    boolean inString = args.size() <= 2;
    char start =
        args.size() > 2 && !args.get(2).asString().isEmpty() ? args.get(2).asString().charAt(0) : 0;
    char end =
        args.size() > 3 && !args.get(3).asString().isEmpty() ? args.get(3).asString().charAt(0) : 0;
    StringBuilder out = new StringBuilder();
    int i = 0;
    while (i < s.length() && !ctx.command().invocationLimitReached()) {
      if (!inString) {
        while (i < s.length() && s.charAt(i) != start) {
          appendSafeChar(out, s.charAt(i++));
        }
        if (i >= s.length()) {
          break;
        }
        i++;
        if (i >= s.length()) {
          break;
        }
        inString = true;
      }
      if (s.charAt(i) == end) {
        i++;
        inString = false;
        continue;
      }
      Value character = Value.of(String.valueOf(s.charAt(i++)));
      appendSafeStr(out, evaluateAsExecutor(ctx, text, List.of(character)).asString());
    }
    return Value.of(out.toString());
  }

  // --- default() family: lazy, evaluate their arguments themselves ---

  /**
   * {@code default(obj/attr, fallback)}: the attribute's text if it exists and is readable, else
   * {@code fallback} evaluated. An unreadable attribute yields its permission message <em>followed
   * by</em> the fallback (C writes the message, then carries on).
   */
  @MushFunction(name = "default", lazy = true, minArgs = 2, maxArgs = 2)
  public static Value defaultFunction(ExecutionContext ctx, List<Expression> args) {
    return handleDefault(ctx, args, false);
  }

  /**
   * {@code edefault(obj/attr, fallback)}: {@link #defaultFunction}, evaluating the text like {@link
   * #getEval}.
   */
  @MushFunction(name = "edefault", lazy = true, minArgs = 2, maxArgs = 2)
  public static Value edefault(ExecutionContext ctx, List<Expression> args) {
    return handleDefault(ctx, args, true);
  }

  private static Value handleDefault(
      ExecutionContext ctx, List<Expression> args, boolean evaluate) {
    String spec = args.get(0).evaluateExpression(ctx).asString();
    StringBuilder out = new StringBuilder();
    Target target = parseAttrib(ctx, spec);
    if (target != null
        && target.attribute() != null
        && !target.attribute().hasFlag(AttributeFlag.IS_LOCK)) {
      if (!target.resolved().isEmpty()) {
        Value denied = readDenied(ctx, target);
        if (denied == null) {
          return evaluate ? evaluateAsGetEval(ctx, target) : Value.of(target.resolved().text());
        }
        out.append(denied.asString());
      }
    }
    out.append(args.get(1).evaluateExpression(ctx).asString());
    return Value.of(out.toString());
  }

  /**
   * {@code udefault(obj/attr, fallback, args...)}: {@code u(obj/attr, args...)} if the attribute
   * exists and is readable, else {@code fallback} evaluated (after the permission message, as with
   * {@link #defaultFunction}). Fewer than two arguments is {@code ""}. The {@code args} are only
   * evaluated if the attribute is used, and only the first ten of them ({@code NUM_ENV_VARS}, what
   * {@code %0}-{@code %9} can reach): as in C, any further ones are never evaluated, so their side
   * effects don't happen.
   */
  @MushFunction(name = "udefault", lazy = true)
  public static Value udefault(ExecutionContext ctx, List<Expression> args) {
    if (args.size() < 2) {
      return Value.of("");
    }
    String spec = args.get(0).evaluateExpression(ctx).asString();
    StringBuilder out = new StringBuilder();
    Target code = findCode(ctx, spec);
    if (code != null && !code.resolved().isEmpty()) {
      Value denied = readDenied(ctx, code);
      if (denied == null) {
        int end = Math.min(args.size(), 2 + NUM_ENV_VARS);
        List<Value> values = new ArrayList<>(end - 2);
        for (int i = 2; i < end; i++) {
          values.add(args.get(i).evaluateExpression(ctx));
        }
        return evaluate(
            ctx, code.resolved().text(), UFUN_FLAGS, ctx.withFrame(code.thing(), values));
      }
      out.append(denied.asString());
    }
    out.append(args.get(1).evaluateExpression(ctx).asString());
    return Value.of(out.toString());
  }
}
