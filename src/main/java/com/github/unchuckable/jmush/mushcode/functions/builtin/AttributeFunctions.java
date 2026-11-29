package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.MushFunction.ArityMessage.TOO_FEW_ARGUMENTS;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Attribute-reading functions: {@code get}, {@code xget}, {@code lattr}. All read as the
 * <em>executor</em> ({@code player} in C), with {@code model.AttributeAccess}'s permission checks
 * and {@code model.ObjectMatching}'s object lookup.
 */
public final class AttributeFunctions {

  private static final Value NO_MATCH = Value.of("#-1 NO MATCH");

  private AttributeFunctions() {
    // static provider class, do not instantiate
  }

  /** An {@code obj/attr} reference resolved the way {@code parse_attrib} does. */
  record Target(MushObject thing, AttributeDefinition attribute) {}

  /**
   * {@code parse_attrib}: splits at the first {@code /}, matches the object ({@code
   * parse_thing_slash}, quietly), and looks the attribute up by name. Empty if there's no {@code /}
   * or the object doesn't match (C's {@code #-1 NO MATCH}); a target with a {@code null} attribute
   * if the name doesn't resolve or the viewer can't see it ({@code See_attr}, on the inherited
   * value) -- C then returns {@code ""}.
   */
  static Optional<Target> parseAttrib(ExecutionContext ctx, String spec) {
    int slash = spec.indexOf('/');
    if (slash < 0) {
      return Optional.empty();
    }
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.match(db, player, spec.substring(0, slash));
    if (thing == null) {
      return Optional.empty();
    }
    AttributeDefinition attribute = db.attributes().byName(spec.substring(slash + 1)).orElse(null);
    if (attribute != null) {
      Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
      if (!AttributeAccess.seeAttr(
          db, player, thing, attribute, resolved.owner(), resolved.flags())) {
        attribute = null;
      }
    }
    return Optional.of(new Target(thing, attribute));
  }

  /**
   * {@code get(obj/attr)}: the attribute's text, inherited, if the executor may read it. An
   * unmatched object (or no {@code /}) is {@code #-1 NO MATCH}; an unknown or invisible attribute
   * is {@code ""} (C's {@code parse_attrib} drops it before any permission message, so lock
   * attributes -- never visible to {@code See_attr} -- always read as {@code ""}); a visible one
   * that can't be read from here is {@code check_read_perms}' message ({@code #-1 TOO FAR AWAY TO
   * SEE} for a remote {@code Desc}).
   */
  @MushFunction(name = "get")
  public static Value get(ExecutionContext ctx, Value spec) {
    return read(ctx, spec.asString());
  }

  /** {@code xget(obj, attr)}: {@code get(obj/attr)}, but {@code ""} if either part is empty. */
  @MushFunction(name = "xget")
  public static Value xget(ExecutionContext ctx, Value object, Value attribute) {
    if (object.asString().isEmpty() || attribute.asString().isEmpty()) {
      return Value.of("");
    }
    return read(ctx, object.asString() + "/" + attribute.asString());
  }

  private static Value read(ExecutionContext ctx, String spec) {
    Optional<Target> target = parseAttrib(ctx, spec);
    if (target.isEmpty()) {
      return NO_MATCH;
    }
    AttributeDefinition attribute = target.get().attribute();
    if (attribute == null) {
      return Value.of("");
    }
    Database db = ctx.database();
    MushObject thing = target.get().thing();
    Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
    ReadCheck check = AttributeAccess.checkRead(db, ctx.getExecutor(), thing, attribute, resolved);
    return Value.of(check == ReadCheck.ALLOWED ? resolved.text() : check.message());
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
    String text = spec.asString();
    int slash = text.indexOf('/');
    String objectName = slash < 0 ? text : text.substring(0, slash);
    String pattern = slash < 0 ? "*" : text.substring(slash + 1);
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.match(db, player, objectName);
    if (thing == null) {
      return db.config().lattrOldstyle() ? Value.of("") : NO_MATCH;
    }
    StringBuilder out = new StringBuilder();
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : thing.getAttributes().entrySet()) {
      AttributeDefinition attribute = entry.getKey();
      if (db.attributes().byName(attribute.name()).orElse(null) != attribute) {
        continue; // a deleted definition: atr_num finds nothing
      }
      Resolved resolved = AttributeAccess.get(thing, attribute);
      boolean ok =
          AttributeAccess.seeAttr(db, player, thing, attribute, resolved.owner(), resolved.flags());
      if (ok
          && attribute == BuiltinAttributes.DESC
          && !db.config().readRemoteDesc()
          && !AttributeAccess.examinable(db, player, thing)) {
        ok = false;
      }
      if (ok && WildcardMatcher.matches(pattern, attribute.name())) {
        if (out.length() > 0) {
          out.append(' ');
        }
        out.append(attribute.name());
      }
    }
    return Value.of(out.toString());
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
  private static final EvalFlags FIGNORE_FLAGS = EvalFlags.DEFAULT.withFunctionCheck(false);

  /** A user-function attribute found the way {@code do_ufun} finds it. */
  private record Code(MushObject thing, AttributeDefinition attribute, Resolved resolved) {}

  /**
   * {@code do_ufun}'s lookup, shared by {@code u}/{@code map}/{@code filter}/...: {@code obj/attr}
   * via {@code parse_attrib} (an unknown or invisible attribute finds nothing), or -- when that
   * doesn't parse (no {@code /}, or no such object) -- the whole argument as an attribute name on
   * the executor itself. Empty if nothing is found.
   */
  private static Optional<Code> findCode(ExecutionContext ctx, String spec) {
    Database db = ctx.database();
    MushObject thing;
    AttributeDefinition attribute;
    Optional<Target> target = parseAttrib(ctx, spec);
    if (target.isPresent()) {
      thing = target.get().thing();
      attribute = target.get().attribute();
    } else {
      thing = ctx.getExecutor();
      attribute = db.attributes().byName(spec).orElse(null);
    }
    if (attribute == null) {
      return Optional.empty();
    }
    return Optional.of(
        new Code(thing, attribute, AttributeAccess.getInherited(db, thing, attribute)));
  }

  /** {@code findCode}, then the {@code map}/{@code filter} gate: non-empty and {@code See_attr}. */
  private static Optional<Code> findVisibleCode(ExecutionContext ctx, String spec) {
    return findCode(ctx, spec)
        .filter(
            code ->
                !code.resolved().isEmpty()
                    && AttributeAccess.seeAttr(
                        ctx.database(),
                        ctx.getExecutor(),
                        code.thing(),
                        code.attribute(),
                        code.resolved().owner(),
                        code.resolved().flags()));
  }

  private static Value evaluate(
      ExecutionContext ctx, String text, EvalFlags flags, ExecutionContext frame) {
    return ctx.parser().parseCached(text, flags).evaluateExpression(frame);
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
    Value[] saved = new Value[CommandState.REGISTER_COUNT];
    for (int i = 0; i < saved.length; i++) {
      saved[i] = state.getRegister(i);
    }
    try {
      return ufun(ctx, args);
    } finally {
      for (int i = 0; i < saved.length; i++) {
        state.setRegister(i, saved[i]);
      }
    }
  }

  private static Value ufun(ExecutionContext ctx, List<Value> args) {
    Optional<Code> found = findCode(ctx, args.get(0).asString());
    if (found.isEmpty() || found.get().resolved().isEmpty()) {
      return Value.of("");
    }
    Code code = found.get();
    ReadCheck check =
        AttributeAccess.checkRead(
            ctx.database(), ctx.getExecutor(), code.thing(), code.attribute(), code.resolved());
    if (check != ReadCheck.ALLOWED) {
      return Value.of(check.message());
    }
    return evaluate(
        ctx,
        code.resolved().text(),
        UFUN_FLAGS,
        ctx.withFrame(code.thing(), args.subList(1, args.size())));
  }

  /**
   * {@code v(name)}: a name of two or more characters starting with a letter is an attribute on the
   * executor (inherited, {@code See_attr}-checked, else {@code ""}); anything else is the
   * substitution {@code %name} -- {@code v(0)} is {@code %0}, {@code v(N)} is {@code %N}.
   */
  @MushFunction(name = "v")
  public static Value v(ExecutionContext ctx, Value name) {
    String text = name.asString();
    if (text.length() >= 2 && isAsciiLetter(text.charAt(0))) {
      Database db = ctx.database();
      MushObject player = ctx.getExecutor();
      Optional<AttributeDefinition> attribute = db.attributes().byName(text);
      if (attribute.isEmpty()) {
        return Value.of("");
      }
      Resolved resolved = AttributeAccess.getInherited(db, player, attribute.get());
      boolean visible =
          AttributeAccess.seeAttr(
              db, player, player, attribute.get(), resolved.owner(), resolved.flags());
      return Value.of(visible ? resolved.text() : "");
    }
    return evaluate(ctx, "%" + text, FIGNORE_FLAGS, ctx);
  }

  private static boolean isAsciiLetter(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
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
   * #FIGNORE_FLAGS}) and without arguments.
   */
  @MushFunction(name = "get_eval")
  public static Value getEval(ExecutionContext ctx, Value spec) {
    Optional<Target> target = parseAttrib(ctx, spec.asString());
    if (target.isEmpty()) {
      return NO_MATCH;
    }
    AttributeDefinition attribute = target.get().attribute();
    if (attribute == null) {
      return Value.of("");
    }
    Database db = ctx.database();
    MushObject thing = target.get().thing();
    Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
    ReadCheck check = AttributeAccess.checkRead(db, ctx.getExecutor(), thing, attribute, resolved);
    if (check != ReadCheck.ALLOWED) {
      return Value.of(check.message());
    }
    return evaluate(
        ctx, resolved.text(), FIGNORE_FLAGS, ctx.withFrame(thing, ctx.getExecutor(), List.of()));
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
    Optional<Code> code = findVisibleCode(ctx, args.get(0).asString());
    if (code.isEmpty()) {
      return Value.of("");
    }
    StringBuilder out = new StringBuilder();
    for (String element : splitTokens(trimSpaceSep(args.get(1).asString(), sep), sep)) {
      if (ctx.command().invocationLimitReached()) {
        break;
      }
      if (out.length() > 0) {
        appendSafeSep(out, osep);
      }
      String result =
          evaluate(
                  ctx,
                  code.get().resolved().text(),
                  LIST_FLAGS,
                  ctx.withFrame(ctx.getExecutor(), List.of(Value.of(element))))
              .asString();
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
    Optional<Code> code = findVisibleCode(ctx, args.get(0).asString());
    if (code.isEmpty()) {
      return Value.of("");
    }
    StringBuilder out = new StringBuilder();
    for (String element : splitTokens(trimSpaceSep(args.get(1).asString(), sep), sep)) {
      Value result =
          evaluate(
              ctx,
              code.get().resolved().text(),
              LIST_FLAGS,
              ctx.withFrame(ctx.getExecutor(), List.of(Value.of(element))));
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
    Optional<Code> code = findVisibleCode(ctx, args.get(0).asString());
    if (code.isEmpty()) {
      return Value.of("");
    }
    String text = code.get().resolved().text();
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
    Value result =
        evaluate(ctx, text, LIST_FLAGS, ctx.withFrame(ctx.getExecutor(), List.of(first, second)));
    while (next < tokens.size() && !ctx.command().invocationLimitReached()) {
      Value element = Value.of(tokens.get(next++));
      result =
          evaluate(
              ctx, text, LIST_FLAGS, ctx.withFrame(ctx.getExecutor(), List.of(result, element)));
    }
    return result;
  }

  /**
   * {@code foreach(attr, string[, start[, end]])}: evaluates {@code attr} once per character (as
   * {@code %0}) of the space-trimmed {@code string}, concatenating the results. With {@code start}
   * (and {@code end}) tokens, only characters between them are evaluated; the rest are copied
   * through, and the tokens themselves are dropped. Stops at the invocation limit.
   */
  @MushFunction(name = "foreach", minArgs = 2, maxArgs = 4)
  public static Value foreach(ExecutionContext ctx, List<Value> args) {
    Optional<Code> code = findVisibleCode(ctx, args.get(0).asString());
    if (code.isEmpty()) {
      return Value.of("");
    }
    String text = code.get().resolved().text();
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
      appendSafeStr(
          out,
          evaluate(ctx, text, LIST_FLAGS, ctx.withFrame(ctx.getExecutor(), List.of(character)))
              .asString());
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
    Optional<Target> target = parseAttrib(ctx, spec);
    if (target.isPresent()
        && target.get().attribute() != null
        && !target.get().attribute().hasFlag(AttributeFlag.IS_LOCK)) {
      Database db = ctx.database();
      MushObject thing = target.get().thing();
      AttributeDefinition attribute = target.get().attribute();
      Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
      if (!resolved.isEmpty()) {
        ReadCheck check =
            AttributeAccess.checkRead(db, ctx.getExecutor(), thing, attribute, resolved);
        if (check == ReadCheck.ALLOWED) {
          if (!evaluate) {
            return Value.of(resolved.text());
          }
          return evaluate(
              ctx,
              resolved.text(),
              FIGNORE_FLAGS,
              ctx.withFrame(thing, ctx.getExecutor(), List.of()));
        }
        out.append(check.message());
      }
    }
    out.append(args.get(1).evaluateExpression(ctx).asString());
    return Value.of(out.toString());
  }

  /**
   * {@code udefault(obj/attr, fallback, args...)}: {@code u(obj/attr, args...)} if the attribute
   * exists and is readable, else {@code fallback} evaluated (after the permission message, as with
   * {@link #defaultFunction}). Fewer than two arguments is {@code ""}. The {@code args} are only
   * evaluated if the attribute is used.
   */
  @MushFunction(name = "udefault", lazy = true)
  public static Value udefault(ExecutionContext ctx, List<Expression> args) {
    if (args.size() < 2) {
      return Value.of("");
    }
    String spec = args.get(0).evaluateExpression(ctx).asString();
    StringBuilder out = new StringBuilder();
    Optional<Code> found = findCode(ctx, spec);
    if (found.isPresent() && !found.get().resolved().isEmpty()) {
      Code code = found.get();
      ReadCheck check =
          AttributeAccess.checkRead(
              ctx.database(), ctx.getExecutor(), code.thing(), code.attribute(), code.resolved());
      if (check == ReadCheck.ALLOWED) {
        List<Value> values = new ArrayList<>();
        for (int i = 2; i < args.size(); i++) {
          values.add(args.get(i).evaluateExpression(ctx));
        }
        return evaluate(
            ctx, code.resolved().text(), UFUN_FLAGS, ctx.withFrame(code.thing(), values));
      }
      out.append(check.message());
    }
    out.append(args.get(1).evaluateExpression(ctx).asString());
    return Value.of(out.toString());
  }
}
