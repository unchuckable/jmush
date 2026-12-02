package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseFillChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.TransientState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.expressions.RawArgument;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.List;

/**
 * Object stacks and x-variables ({@code funceval.c}): {@code push}/{@code pop}/{@code toss}/{@code
 * popn}/{@code peek}/{@code dup}/{@code swap}/{@code empty}/{@code items}/{@code lstack}, and
 * {@code setx}/{@code x}/{@code xvars}/{@code let}/{@code lvars}/{@code clearvars} (with the
 * parser's {@code %_}). The state lives on each object, see {@link TransientState}.
 *
 * <p>Stack functions act on the executor's stack, or -- given an object first -- on one it controls
 * ({@code stack_object}: the noisy match, then "Permission denied." and nothing). Variable
 * functions only ever see the executor's own variables.
 */
public final class VariableFunctions {

  private VariableFunctions() {
    // static provider class, do not instantiate
  }

  // --- stacks ---

  /** {@code stack_object}: the object named {@code name}, if it's good and controlled. */
  private static MushObject stackObject(ExecutionContext ctx, Value name) {
    MushObject it = ObjectFunctions.matchThing(ctx, name.asString());
    if (it == null || !it.getType().isGood()) {
      return null;
    }
    if (!AttributeAccess.controls(ctx, ctx.getExecutor(), it)) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), ObjectFunctions.NOPERM_MESSAGE);
      return null;
    }
    return it;
  }

  /** The stack's owner for an optional leading object argument: the executor if absent. */
  private static MushObject optionalStackObject(ExecutionContext ctx, List<Value> args) {
    return args.isEmpty() ? ctx.getExecutor() : stackObject(ctx, args.get(0));
  }

  /** An optional position argument: 0 if absent or empty, else {@code atoi}. */
  private static int position(List<Value> args, int index) {
    return args.size() > index && !args.get(index).asString().isEmpty()
        ? args.get(index).atoi()
        : 0;
  }

  private static int stackLimit(ExecutionContext ctx) {
    return ctx.database().config().stackLimit();
  }

  /** {@code push([obj,] data)}: pushes {@code data} onto the stack. */
  @MushFunction(name = "push", minArgs = 1, maxArgs = 2)
  public static Value push(ExecutionContext ctx, List<Value> args) {
    MushObject it = args.size() < 2 ? ctx.getExecutor() : stackObject(ctx, args.get(0));
    if (it != null) {
      it.getTransientState().push(args.get(args.size() - 1).asString(), stackLimit(ctx));
    }
    return Value.of("");
  }

  /**
   * {@code dup([obj[, pos]])}: pushes a copy of the item {@code pos} below the top (default the
   * top), or notifies "No such item on stack.".
   */
  @MushFunction(name = "dup", minArgs = 0, maxArgs = 2)
  public static Value dup(ExecutionContext ctx, List<Value> args) {
    MushObject it = optionalStackObject(ctx, args);
    if (it == null) {
      return Value.of("");
    }
    TransientState state = it.getTransientState();
    String item = state.stackItem(position(args, 1));
    if (item == null) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), "No such item on stack.");
    } else {
      state.push(item, stackLimit(ctx));
    }
    return Value.of("");
  }

  /** {@code swap([obj])}: swaps the top two items, or notifies "Not enough items on stack.". */
  @MushFunction(name = "swap", minArgs = 0, maxArgs = 1)
  public static Value swap(ExecutionContext ctx, List<Value> args) {
    MushObject it = optionalStackObject(ctx, args);
    if (it != null && !it.getTransientState().swap()) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), "Not enough items on stack.");
    }
    return Value.of("");
  }

  /** {@code pop([obj[, pos]])}: removes and returns the item {@code pos} below the top. */
  @MushFunction(name = "pop", minArgs = 0, maxArgs = 2)
  public static Value pop(ExecutionContext ctx, List<Value> args) {
    return handlePop(ctx, args, true);
  }

  /** {@code toss([obj[, pos]])}: {@link #pop} without the result. */
  @MushFunction(name = "toss", minArgs = 0, maxArgs = 2)
  public static Value toss(ExecutionContext ctx, List<Value> args) {
    return handlePop(ctx, args, false);
  }

  private static Value handlePop(ExecutionContext ctx, List<Value> args, boolean output) {
    MushObject it = optionalStackObject(ctx, args);
    if (it == null) {
      return Value.of("");
    }
    List<String> removed = it.getTransientState().remove(position(args, 1), 1);
    return output && !removed.isEmpty() ? Value.of(removed.get(0)) : Value.of("");
  }

  /**
   * {@code popn(obj, pos, n[, sep])}: removes {@code n} items from {@code pos} down and returns
   * them -- as C writes them: the separator once, before the first, and the items run together
   * after it ({@code fun_popn} only prints it while its {@code first} flag is unset).
   */
  @MushFunction(name = "popn", minArgs = 3, maxArgs = 4)
  public static Value popn(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 3);
    MushObject it = stackObject(ctx, args.get(0));
    if (it == null) {
      return Value.of("");
    }
    List<String> removed = it.getTransientState().remove(args.get(1).atoi(), args.get(2).atoi());
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < removed.size(); i++) {
      if (i == 0) {
        appendSafeChar(out, sep);
      }
      if (appendSafeStr(out, removed.get(i))) {
        break;
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code peek([obj[, pos]])}: the item {@code pos} below the top. A wrong count is reported as
   * {@code POP}'s, as C's {@code fun_peek} names it.
   */
  @MushFunction(name = "peek")
  public static Value peek(ExecutionContext ctx, List<Value> args) {
    checkArgRange("POP", args, 0, 2);
    MushObject it = optionalStackObject(ctx, args);
    if (it == null) {
      return Value.of("");
    }
    TransientState state = it.findTransientState();
    String item = state == null ? null : state.stackItem(position(args, 1));
    return item == null ? Value.of("") : Value.of(item);
  }

  /** {@code empty([obj])}: clears the stack. */
  @MushFunction(name = "empty", minArgs = 0, maxArgs = 1)
  public static Value empty(ExecutionContext ctx, List<Value> args) {
    MushObject it = optionalStackObject(ctx, args);
    if (it != null && it.findTransientState() != null) {
      it.getTransientState().clearStack();
    }
    return Value.of("");
  }

  /** {@code items([obj])}: how many items are on the stack. C checks no argument count. */
  @MushFunction(name = "items")
  public static Value items(ExecutionContext ctx, List<Value> args) {
    MushObject it = optionalStackObject(ctx, args);
    if (it == null) {
      return Value.of("");
    }
    TransientState state = it.findTransientState();
    return Value.ofInt(state == null ? 0 : state.stackSize());
  }

  /** {@code lstack([obj[, sep]])}: the stack, top first. */
  @MushFunction(name = "lstack", minArgs = 0, maxArgs = 2)
  public static Value lstack(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    MushObject it = optionalStackObject(ctx, args);
    if (it == null) {
      return Value.of("");
    }
    TransientState state = it.findTransientState();
    StringBuilder out = new StringBuilder();
    for (int i = 0; state != null && i < state.stackSize(); i++) {
      if (i > 0) {
        appendSafeChar(out, sep);
      }
      if (appendSafeStr(out, state.stackItem(i))) {
        break;
      }
    }
    return Value.of(out.toString());
  }

  // --- x-variables ---

  private static void setVariable(ExecutionContext ctx, MushObject obj, String name, String data) {
    if (name.isEmpty()) {
      return;
    }
    obj.getTransientState()
        .setVariable(
            TransientState.variableKey(obj, name), data, ctx.database().config().variablesLimit());
  }

  /** {@code x(name)}: the executor's variable {@code name}, empty if unset. */
  @MushFunction(name = "x")
  public static Value x(ExecutionContext ctx, Value name) {
    MushObject player = ctx.getExecutor();
    TransientState state = player.findTransientState();
    if (state == null) {
      return Value.of("");
    }
    String text = state.variable(TransientState.variableKey(player, name.asString()));
    return text == null ? Value.of("") : Value.of(text);
  }

  /** {@code setx(name, value)}: sets the executor's variable; an empty value deletes it. */
  @MushFunction(name = "setx")
  public static Value setx(ExecutionContext ctx, Value name, Value value) {
    setVariable(ctx, ctx.getExecutor(), name.asString(), value.asString());
    return Value.of("");
  }

  /** {@code list2arr}: {@code trim_space_sep}, then {@code split_token}s (at least one). */
  private static List<String> list2arr(String list, char sep) {
    return splitTokens(trimSpaceSep(list, sep), sep);
  }

  private static final Value UNEQUAL_LISTS = Value.of("#-1 LIST MUST BE OF EQUAL SIZE");

  /**
   * {@code xvars(names, list[, sep])}: sets each of the space-separated {@code names} to the
   * matching element of {@code list}; an empty {@code list} deletes them instead.
   */
  @MushFunction(name = "xvars", minArgs = 2, maxArgs = 3)
  public static Value xvars(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 2);
    MushObject player = ctx.getExecutor();
    List<String> names = list2arr(args.get(0).asString(), ' ');
    String list = args.get(1).asString();
    if (list.isEmpty()) {
      List<String> keys = new ArrayList<>(names.size());
      for (String name : names) {
        keys.add(TransientState.variableKey(player, name));
      }
      player.getTransientState().clearVariables(keys);
      return Value.of("");
    }
    List<String> elements = list2arr(list, sep);
    if (elements.size() != names.size()) {
      return UNEQUAL_LISTS;
    }
    for (int i = 0; i < names.size(); i++) {
      setVariable(ctx, player, names.get(i), elements.get(i));
    }
    return Value.of("");
  }

  private static final EvalFlags LET_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  /**
   * {@code let(names, list, body[, sep])}: sets the variables like {@link #xvars} (but an empty
   * {@code list} leaves them alone), evaluates {@code body}, and then restores what they were. Not
   * quite: like C, only the <em>first</em> name is lowercased before the old values are saved, so a
   * later name with a capital letter finds no old value and is deleted afterwards. The separator is
   * taken as written.
   */
  @MushFunction(name = "let", lazy = true, rawArgs = true, minArgs = 3, maxArgs = 4)
  public static Value let(ExecutionContext ctx, List<Expression> args) {
    char sep = args.size() > 3 ? parseFillChar(Value.of(rawText(args.get(3))), ' ') : ' ';
    String nameText = rawText(args.get(0));
    if (nameText.isEmpty()) {
      return Value.of("");
    }
    MushObject player = ctx.getExecutor();
    List<String> names = list2arr(evaluate(ctx, nameText), ' ');
    String[] old = new String[names.size()];
    TransientState state = player.getTransientState();
    for (int i = 0; i < names.size(); i++) {
      String key = TransientState.variableKey(player, names.get(i));
      boolean asWritten = key.regionMatches(0, names.get(i), 0, key.length());
      old[i] = i == 0 || asWritten ? state.variable(key) : null;
    }
    String listText = rawText(args.get(1));
    if (!listText.isEmpty()) {
      List<String> elements = list2arr(evaluate(ctx, listText), sep);
      if (elements.size() != names.size()) {
        return UNEQUAL_LISTS;
      }
      for (int i = 0; i < names.size(); i++) {
        setVariable(ctx, player, names.get(i), elements.get(i));
      }
    }
    Value result = Value.of(evaluate(ctx, rawText(args.get(2))));
    for (int i = 0; i < names.size(); i++) {
      setVariable(ctx, player, names.get(i), old[i] == null ? "" : old[i]);
    }
    return result;
  }

  private static String evaluate(ExecutionContext ctx, String text) {
    return ctx.parser().parseCached(text, LET_FLAGS).evaluateExpression(ctx).asString();
  }

  private static String rawText(Expression argument) {
    return ((RawArgument) argument).text();
  }

  /** {@code lvars()}: the executor's variable names, in no particular order (C's hash order). */
  @MushFunction(name = "lvars")
  public static Value lvars(ExecutionContext ctx) {
    TransientState state = ctx.getExecutor().findTransientState();
    if (state == null) {
      return Value.of("");
    }
    StringBuilder out = new StringBuilder();
    for (String name : state.variableNames()) {
      if (out.length() > 0) {
        appendSafeChar(out, ' ');
      }
      appendSafeStr(out, name);
    }
    return Value.of(out.toString());
  }

  /** {@code clearvars()}: deletes all of the executor's variables. */
  @MushFunction(name = "clearvars")
  public static Value clearvars(ExecutionContext ctx) {
    TransientState state = ctx.getExecutor().findTransientState();
    if (state != null) {
      state.clearAllVariables();
    }
    return Value.of("");
  }
}
