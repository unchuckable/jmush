package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.SideEffectFunctions;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import com.github.unchuckable.jmush.mushcode.functions.builtin.AttributeFunctions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaNumber;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.OperationHelper;
import org.squiddev.cobalt.UnwindThrowable;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.function.Dispatch;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;
import org.squiddev.cobalt.function.RegisteredFunction;
import org.squiddev.cobalt.lib.CoreLibraries;

/**
 * One call's sandbox: the libraries a script gets, the {@code mush} table and {@code require}. The
 * frame's executor is the object the script runs as.
 */
final class LuaCall {

  private static final int MAX_STRING = LuaEngine.MAX_STRING;

  private static final int MAX_UNPACK = 1000;

  /**
   * The built-ins that evaluate an argument as code: {@code mush.fn} hands arguments over as data,
   * so it hasn't these, nor any function that takes its arguments unevaluated ({@code iter}, {@code
   * switch}). {@code force} has {@code mush.command} instead.
   */
  private static final List<String> EVALUATING =
      List.of("s", "subeval", "v", "columns", "search", "lsearch", "force");

  /** The table functions that loop over lengths a metatable can fake, so each step counts. */
  private static final String TABLE_FUNCTIONS =
      """
      local error = error
      function table.insert(t, pos, value)
        local n = #t
        if value == nil then t[n + 1] = pos return end
        if pos < 1 or pos > n + 1 then error("bad argument #2 to 'insert' (position out of bounds)", 2) end
        for i = n, pos, -1 do t[i + 1] = t[i] end
        t[pos] = value
      end
      function table.remove(t, pos)
        local n = #t
        pos = pos or n
        if pos ~= n and (pos < 1 or pos > n + 1) then error("bad argument #2 to 'remove' (position out of bounds)", 2) end
        local removed = t[pos]
        for i = pos, n - 1 do t[i] = t[i + 1] end
        if pos <= n then t[n] = nil end
        return removed
      end
      function table.move(a, f, e, t, b)
        b = b or a
        if t > f then
          for i = e - f, 0, -1 do b[t + i] = a[f + i] end
        else
          for i = 0, e - f do b[t + i] = a[f + i] end
        end
        return b
      end
      """;

  private final LuaEngine engine;
  private final ExecutionContext frame;
  private final LuaState state;
  private final Database db;
  private final Map<String, LuaValue> loaded = new HashMap<>();
  private final Set<String> loading = new HashSet<>();

  private LuaCall(LuaEngine engine, ExecutionContext frame, LuaState state) {
    this.engine = engine;
    this.frame = frame;
    this.state = state;
    this.db = frame.database();
  }

  /**
   * {@code function} of the module {@code source} (named {@code name}), called with {@code args} as
   * {@code frame}'s executor; its first result as text.
   */
  static String function(
      LuaEngine engine,
      ExecutionContext frame,
      String name,
      String source,
      String function,
      List<String> args)
      throws LuaEngine.Failed {
    return engine.run(
        state -> {
          LuaCall call = new LuaCall(engine, frame, state);
          call.sandbox();
          LuaValue module = call.chunk(name, source).first();
          if (!(module instanceof LuaTable table)
              || function.startsWith("_")
              || !(table.rawget(function) instanceof LuaFunction target)) {
            throw new LuaEngine.Failed("no such function");
          }
          LuaValue[] values = new LuaValue[args.size()];
          for (int i = 0; i < values.length; i++) {
            values[i] = string(args.get(i));
          }
          try {
            return call.argument(
                LuaThread.runMain(state, target, ValueFactory.varargsOf(values)).first());
          } catch (LuaError e) {
            call.report(e);
            throw e;
          }
        });
  }

  /** {@code @lua/eval}: {@code source} run as a chunk, its results as text. */
  static List<String> evaluate(LuaEngine engine, ExecutionContext frame, String source)
      throws LuaEngine.Failed {
    return engine.run(
        state -> {
          LuaCall call = new LuaCall(engine, frame, state);
          call.sandbox();
          Varargs results = call.chunk("eval", source);
          List<String> texts = new ArrayList<>();
          for (int i = 1; i <= results.count(); i++) {
            texts.add(shown(results.arg(i)));
          }
          return texts;
        });
  }

  /** Tells the owner of the script's object where it failed, as {@code print} would. */
  private void report(LuaError error) {
    error.fillTraceback(state);
    tellOwner("script error: " + error.getMessage());
  }

  private void tellOwner(String message) {
    MushObject self = frame.getExecutor();
    MushObject owner = db.get(self.getOwner());
    if (owner != null) {
      String prefix = self.getName() + "(" + self.getDbRef() + ")> ";
      Notify.notify(frame, owner, Lbuf.cap(prefix + message.replace("\n", "\r\n")));
    }
  }

  private Varargs chunk(String name, String source) throws LuaError, CompileException {
    return LuaThread.runMain(
        state, LoadState.interpretedFunction(engine.compile(state, name, source), state.globals()));
  }

  // --- values ----------------------------------------------------------------------------------

  private static LuaString string(String text) {
    return ValueFactory.valueOf(text.getBytes(StandardCharsets.ISO_8859_1));
  }

  /**
   * A Lua value as mushcode text: nil is empty, a boolean 1 or 0. As C's strings, it ends at a NUL
   * and fits an LBUF.
   */
  private static String text(LuaValue value) throws LuaError {
    if (value.isNil()) {
      return "";
    }
    if (value instanceof org.squiddev.cobalt.LuaBoolean) {
      return value.toBoolean() ? "1" : "0";
    }
    if (value instanceof LuaNumber number) {
      return number(number);
    }
    LuaString string = value.checkLuaString();
    if (string.length() > MAX_STRING) {
      throw new LuaError("string too long");
    }
    byte[] bytes = new byte[string.length()];
    string.copyTo(bytes, 0);
    String text = new String(bytes, StandardCharsets.ISO_8859_1);
    int nul = text.indexOf(0);
    return Lbuf.cap(nul < 0 ? text : text.substring(0, nul));
  }

  /**
   * A number as Lua writes it, unless that takes an exponent or is no number: C's {@code atoi}
   * reads {@code 1e+15} as 1, so then as mushcode writes it.
   */
  private static String number(LuaNumber number) throws LuaError {
    double value = number.toDouble();
    String text = number.checkLuaString().toString(); // as tostring() has it
    return text.indexOf('e') >= 0 || Double.isNaN(value) || Double.isInfinite(value)
        ? Lbuf.cap(Value.ofDouble(value).asString())
        : text;
  }

  /**
   * {@link #text}, or a table's elements as a space-separated list, as mushcode takes and gives
   * them: an element that would read as none or several, and a list too long for an LBUF, are
   * errors.
   */
  private String argument(LuaValue value) throws LuaError {
    if (!(value instanceof LuaTable table)) {
      return text(value);
    }
    StringBuilder list = new StringBuilder();
    for (int i = 1, n = table.length(); i <= n; i++) {
      engine.step();
      String item = text(table.rawget(i));
      if (item.isEmpty() || item.indexOf(' ') >= 0) {
        throw new LuaError("list element " + i + " is empty or contains a space");
      }
      if (i > 1) {
        list.append(' ');
      }
      if (list.append(item).length() > Lbuf.MAX_LENGTH) {
        throw new LuaError("list too long");
      }
    }
    return list.toString();
  }

  private static String shown(LuaValue value) throws LuaError {
    if (value.isNil()) {
      return "nil";
    }
    return value.isString() || value instanceof org.squiddev.cobalt.LuaBoolean
        ? text(value)
        : value.typeName();
  }

  private List<String> texts(Varargs args, int from) throws LuaError {
    List<String> texts = new ArrayList<>();
    for (int i = from; i <= args.count(); i++) {
      texts.add(argument(args.arg(i)));
    }
    return texts;
  }

  // --- the sandbox -----------------------------------------------------------------------------

  private void sandbox() throws LuaError, CompileException {
    CoreLibraries.standardGlobals(state);
    LuaTable globals = state.globals();
    for (String name : List.of("load", "loadstring", "setfenv", "getfenv")) {
      globals.rawset(name, Constants.NIL);
    }
    LuaTable string = (LuaTable) globals.rawget("string");
    for (String name : List.of("dump", "pack", "unpack", "packsize")) {
      string.rawset(name, Constants.NIL);
    }
    define(string, "rep", LuaCall::rep);
    LuaTable table = (LuaTable) globals.rawget("table");
    table.rawset("create", Constants.NIL);
    define(table, "unpack", (s, args) -> unpack(args));
    define(table, "concat", (s, args) -> concat(args));
    if (!globals.rawget("unpack").isNil()) {
      globals.rawset("unpack", table.rawget("unpack"));
    }
    chunk("sandbox", TABLE_FUNCTIONS);
    define(table, "sort", (s, args) -> sort(args));

    define(globals, "print", (s, args) -> host(() -> print(args)));
    define(globals, "require", (s, args) -> require(args.arg(1).checkString()));

    LuaTable mush = new LuaTable();
    globals.rawset("mush", mush);
    mush.rawset("executor", string(frame.getExecutor().getDbRef().toString()));
    mush.rawset("enactor", string(frame.getEnactor().getDbRef().toString()));
    define(mush, "command", (s, args) -> host(() -> command(args)));
    define(mush, "eval", (s, args) -> host(() -> eval(text(args.arg(1)))));

    define(mush, "get", (s, args) -> host(() -> get(args)));
    define(mush, "set", (s, args) -> host(() -> set(args)));
    define(mush, "iterAttr", (s, args) -> host(() -> iterAttr(args)));
    define(mush, "names", (s, args) -> host(() -> names(args.arg(1).checkTable())));

    mush.rawset("fn", lookup(name -> function(name, true)));
    mush.rawset("text", lookup(name -> function(name, false)));
  }

  private interface Lookup {
    /** The function {@code name} stands for, or {@code null}. */
    LibFunction.ManyArgs find(String name);
  }

  /** A table whose functions are made when first asked for, and kept in it. */
  private LuaTable lookup(Lookup lookup) throws LuaError {
    LuaTable functions = new LuaTable();
    LuaTable meta = new LuaTable();
    define(
        meta,
        "__index",
        (s, args) -> {
          String name = CLocale.toLower(args.arg(2).checkString());
          LibFunction.ManyArgs body = lookup.find(name);
          if (body == null) {
            return Constants.NIL;
          }
          LuaValue function = RegisteredFunction.ofV(name, body).create();
          args.arg(1).checkTable().rawset(name, function);
          return function;
        });
    functions.setMetatable(state, meta);
    return functions;
  }

  private static void define(LuaTable table, String name, LibFunction.ManyArgs body) {
    table.rawset(name, RegisteredFunction.ofV(name, body).create());
  }

  private interface Host {
    Varargs run() throws LuaError;
  }

  /** {@code body}, with whatever the server unexpectedly throws kept from the script. */
  private static Varargs host(Host body) throws LuaError {
    try {
      return body.run();
    } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
      throw new LuaEngine.HostFailure(e);
    }
  }

  private static Varargs rep(LuaState state, Varargs args) throws LuaError {
    LuaString s = args.arg(1).checkLuaString();
    int n = args.arg(2).checkInteger();
    LuaString separator = args.arg(3).isNil() ? string("") : args.arg(3).checkLuaString();
    if (n <= 0) {
      return string("");
    }
    long length = (long) s.length() * n + (long) separator.length() * (n - 1);
    if (length > MAX_STRING) {
      throw new LuaError("resulting string too large");
    }
    byte[] out = new byte[(int) length];
    int at = 0;
    for (int i = 0; i < n && out.length > 0; i++) {
      if (i > 0) {
        at += copy(separator, out, at);
      }
      at += copy(s, out, at);
    }
    return ValueFactory.valueOf(out);
  }

  private static int copy(LuaString from, byte[] to, int at) {
    from.copyTo(to, at);
    return from.length();
  }

  /** {@code table.concat}, its length checked before anything is copied. */
  private static Varargs concat(Varargs args) throws LuaError {
    LuaTable table = args.arg(1).checkTable();
    LuaString separator = args.arg(2).isNil() ? string("") : args.arg(2).checkLuaString();
    int first = args.arg(3).isNil() ? 1 : args.arg(3).checkInteger();
    int last = args.arg(4).isNil() ? table.length() : args.arg(4).checkInteger();
    List<LuaString> parts = new ArrayList<>();
    long length = 0;
    for (long i = first; i <= last; i++) {
      LuaValue value = table.rawget((int) i);
      if (!value.isString()) {
        throw new LuaError("invalid value at index " + i + " in table for 'concat'");
      }
      LuaString part = value.checkLuaString();
      parts.add(part);
      // the separators count too, or a range of empty strings would go on for ever
      length += part.length() + (i > first ? separator.length() : 0);
      if (length > MAX_STRING || parts.size() > MAX_STRING) {
        throw new LuaError("resulting string too large");
      }
    }
    byte[] out = new byte[(int) length];
    int at = 0;
    for (int i = 0; i < parts.size(); i++) {
      if (i > 0) {
        at += copy(separator, out, at);
      }
      at += copy(parts.get(i), out, at);
    }
    return ValueFactory.valueOf(out);
  }

  /**
   * {@code table.sort}: a stable merge sort over the raw elements, every comparison counted against
   * the budget. It tolerates an order function that contradicts itself.
   */
  private Varargs sort(Varargs args) throws LuaError {
    LuaTable table = args.arg(1).checkTable();
    LuaValue less = args.arg(2).isNil() ? null : args.arg(2).checkFunction();
    LuaValue[] values = new LuaValue[table.length()];
    for (int i = 0; i < values.length; i++) {
      values[i] = table.rawget(i + 1);
    }
    try {
      mergeSort(values.clone(), values, 0, values.length, less);
    } catch (UnwindThrowable e) {
      throw new LuaError("can't yield inside table.sort");
    }
    for (int i = 0; i < values.length; i++) {
      table.rawset(i + 1, values[i]);
    }
    return Constants.NONE;
  }

  /** Sorts {@code to[from..end)}, which {@code work} holds a copy of. */
  private void mergeSort(LuaValue[] work, LuaValue[] to, int from, int end, LuaValue less)
      throws LuaError, UnwindThrowable {
    if (end - from < 2) {
      return;
    }
    int middle = (from + end) >>> 1;
    mergeSort(to, work, from, middle, less);
    mergeSort(to, work, middle, end, less);
    for (int i = from, left = from, right = middle; i < end; i++) {
      boolean takeRight = false;
      if (left < middle && right < end) {
        engine.step();
        takeRight =
            less == null
                ? OperationHelper.lt(state, work[right], work[left])
                : Dispatch.call(state, less, work[right], work[left]).toBoolean();
      }
      to[i] = takeRight || left >= middle ? work[right++] : work[left++];
    }
  }

  private static Varargs unpack(Varargs args) throws LuaError {
    LuaTable table = args.arg(1).checkTable();
    int first = args.arg(2).isNil() ? 1 : args.arg(2).checkInteger();
    int last = args.arg(3).isNil() ? table.length() : args.arg(3).checkInteger();
    if (last < first) {
      return Constants.NONE;
    }
    if ((long) last - first >= MAX_UNPACK) {
      throw new LuaError("too many results to unpack");
    }
    LuaValue[] values = new LuaValue[last - first + 1];
    for (int i = 0; i < values.length; i++) {
      values[i] = table.rawget(first + i);
    }
    return ValueFactory.varargsOf(values);
  }

  // --- the game --------------------------------------------------------------------------------

  private Varargs print(Varargs args) throws LuaError {
    List<String> words = new ArrayList<>();
    for (int i = 1; i <= args.count(); i++) {
      words.add(shown(args.arg(i)));
    }
    tellOwner(String.join("  ", words));
    return Constants.NONE;
  }

  /**
   * {@code mush.fn.<name>} ({@code typed}: a result of the type the function declares) or {@code
   * mush.text.<name>} (what mushcode would see).
   */
  private LibFunction.ManyArgs function(String name, boolean typed) {
    FunctionRegistry.FunctionEntry entry = findFunction(name);
    if (entry == null) {
      return null;
    }
    boolean isEval = entry == frame.parser().functions().lookup("eval");
    return (s, args) ->
        host(
            () -> {
              if (isEval && args.count() == 1) {
                throw new LuaError("use mush.eval to evaluate text");
              }
              Value result = result(entry, texts(args, 1));
              return typed ? typed(name, entry.returns(), result) : string(result.asString());
            });
  }

  /**
   * {@code result} as the type {@code kind} stands for: {@code nil} for no number or object, an
   * error for text that isn't of the kind, which is how such a function fails.
   */
  private LuaValue typed(String name, ResultKind kind, Value result) throws LuaError {
    String text = result.asString();
    switch (kind) {
      case TEXT:
        return string(text);
      case LIST:
        if (result instanceof ListValue list) {
          return table(list.items());
        }
        break;
      case BOOLEAN:
        if (text.equals("1") || text.equals("0")) {
          return ValueFactory.valueOf(text.equals("1"));
        }
        break;
      case NUMBER, POSITION:
        if (text.isEmpty()
            || text.equals("#-1")
            || (kind == ResultKind.POSITION && text.equals("0"))) {
          return Constants.NIL;
        }
        if (text.charAt(0) != '#') {
          return ValueFactory.valueOf(result.aton());
        }
        break;
      case DBREF:
        // nothing, an ambiguous name, a player pfind() doesn't know, zone() without zones
        if (text.isEmpty()
            || text.equals("#-1")
            || text.equals("#-2")
            || text.equals(MushErrors.NO_MATCH)) {
          return Constants.NIL;
        }
        if (CNumbers.isInteger(text, 1, text.length())) {
          return string(text);
        }
        break;
    }
    throw new LuaError(
        name
            + ": "
            + (text.isEmpty() || text.equals("#-1")
                ? "no such object, or permission denied"
                : text));
  }

  private LuaTable table(List<String> items) throws LuaError {
    engine.checkLimits();
    LuaTable table = new LuaTable();
    int count = 0;
    for (String item : items) {
      engine.step();
      table.rawset(++count, string(item));
    }
    return table;
  }

  private FunctionRegistry.FunctionEntry findFunction(String name) {
    FunctionRegistry.FunctionEntry entry = frame.parser().functions().lookup(name);
    return entry == null || entry.lazy() || evaluates(entry) ? null : entry;
  }

  /**
   * Whether {@code entry} is one of {@link #EVALUATING}, by entry as an alias is the same function;
   * looked up every time, as {@code function_access} gives a function a new one.
   */
  private boolean evaluates(FunctionRegistry.FunctionEntry entry) {
    for (String name : EVALUATING) {
      if (frame.parser().functions().lookup(name) == entry) {
        return true;
      }
    }
    return false;
  }

  private String call(FunctionRegistry.FunctionEntry entry, List<String> args) throws LuaError {
    return result(entry, args).asString();
  }

  /** The result of a built-in, a refusal (arguments, permission, limit) raised as an error. */
  private Value result(FunctionRegistry.FunctionEntry entry, List<String> args) throws LuaError {
    List<Expression> values = new ArrayList<>(args.size());
    if (entry.catenateArgs()) {
      values.add(Value.of(String.join(",", args)));
    } else {
      for (String arg : args) {
        values.add(Value.of(arg));
      }
    }
    CommandState state = frame.command();
    state.clearRefusal();
    Value result = entry.handlerFor(EvalFlags.DEFAULT).execute(frame, values);
    if (state.refusal() == result) {
      throw new LuaError(result.asString());
    }
    return result;
  }

  /** {@code mush.get(object, attribute)}: {@code get()}'s text, {@code nil} for no such object. */
  private Varargs get(Varargs args) throws LuaError {
    args.arg(1).checkString();
    args.arg(2).checkString();
    String object = text(args.arg(1));
    if (object.indexOf('/') >= 0) {
      throw new LuaError("mush.get: the object can't contain '/'");
    }
    String spec = object + "/" + text(args.arg(2));
    FunctionRegistry.FunctionEntry get = frame.parser().functions().lookup("get");
    String value = call(get, List.of(spec));
    return Matching.parseAttrib(frame, spec) == null ? Constants.NIL : string(value);
  }

  /**
   * {@code mush.set(object, attribute, value)}: stores the value literally, {@code nil} or {@code
   * ""} clearing the attribute; the checks of {@code set()}, its {@code function_access} included.
   */
  private Varargs set(Varargs args) throws LuaError {
    args.arg(1).checkString();
    args.arg(2).checkString();
    String object = text(args.arg(1));
    String attribute = text(args.arg(2));
    String value = text(args.arg(3));
    if (!frame.parser().functions().mayCall("set", frame)) {
      throw new LuaError("permission denied");
    }
    CommandState state = frame.command();
    Value limit = state.enterFunction();
    state.exitFunction();
    if (limit != null) {
      throw new LuaError(limit.asString());
    }
    String result = SideEffectFunctions.setLiteral(frame, object, attribute, value).asString();
    if (result.startsWith("#-1")) { // set() answers with nothing but failures
      throw new LuaError(result);
    }
    return Constants.NONE;
  }

  // --- object helpers --------------------------------------------------------------------------

  /**
   * {@code for name, value in mush.iterAttr(object, pattern)}: the attributes {@code
   * lattr(object/pattern)} lists, with what {@code get()} gives for each, read straight off the
   * object. The names are taken when the loop starts; each value, and the permission to read it,
   * when its turn comes, {@code nil} for one that may not be read. The listing counts as one
   * function call.
   */
  private Varargs iterAttr(Varargs args) throws LuaError {
    args.arg(1).checkString();
    String name = text(args.arg(1));
    String pattern = args.arg(2).isNil() ? "*" : text(args.arg(2));
    mayRead();
    CommandState command = frame.command();
    Value limit = command.enterFunction();
    command.exitFunction();
    if (limit != null) {
      throw new LuaError(limit.asString());
    }
    MushObject thing = ObjectMatching.match(frame, frame.getExecutor(), name);
    List<AttributeDefinition> found =
        thing == null ? List.of() : Matching.wildAttributes(frame, thing, pattern);
    engine.checkLimits();
    int[] next = {0};
    return RegisteredFunction.ofV(
            "iterAttr", (s, ignored) -> host(() -> nextAttribute(thing, found, next)))
        .create();
  }

  private Varargs nextAttribute(MushObject thing, List<AttributeDefinition> found, int[] next)
      throws LuaError {
    while (next[0] < found.size()) {
      engine.step();
      AttributeDefinition attribute = found.get(next[0]++);
      // the script may have destroyed the object, or the definition, since the loop started
      if (db.get(thing.getDbRef().number()) != thing || thing.hasFlag(Flag.GOING)) {
        break;
      }
      if (!db.attributes().isCurrent(attribute)) {
        continue;
      }
      mayRead();
      CommandState state = frame.command();
      state.clearRefusal();
      Value value = AttributeFunctions.textOf(frame, Matching.attribOf(frame, thing, attribute));
      return ValueFactory.varargsOf(
          string(attribute.name()),
          state.refusal() == value ? Constants.NIL : string(Lbuf.cap(value.asString())));
    }
    return Constants.NIL;
  }

  /** {@code function_access} on {@code lattr} and {@code get} covers reading this way too. */
  private void mayRead() throws LuaError {
    FunctionRegistry functions = frame.parser().functions();
    if (!functions.mayCall("lattr", frame) || !functions.mayCall("get", frame)) {
      throw new LuaError("permission denied");
    }
  }

  /** {@code mush.names(objects)}: {@code name()} of each, in the same order. */
  private Varargs names(LuaTable objects) throws LuaError {
    FunctionRegistry.FunctionEntry name = findFunction("name");
    LuaTable names = new LuaTable();
    for (int i = 1, n = objects.length(); i <= n; i++) {
      engine.step();
      names.rawset(i, string(call(name, List.of(text(objects.rawget(i))))));
    }
    return names;
  }

  /** {@code mush.eval(text)}: the one way to run text as mushcode. */
  private Varargs eval(String text) {
    return string(frame.parser().evaluate(frame, text, EvalFlags.DEFAULT).asString());
  }

  /** {@code mush.command(command, ...)}: queued for the executor, the values as {@code %0}-. */
  private Varargs command(Varargs args) throws LuaError {
    args.arg(1).checkString();
    String command = text(args.arg(1));
    List<String> values = texts(args, 2);
    if (values.size() > 10) {
      throw new LuaError("at most 10 values");
    }
    Queue.add(
        frame,
        frame.getExecutor(),
        frame.getEnactor(),
        command,
        values,
        frame.command().registerTexts());
    return Constants.NONE;
  }

  // --- require ---------------------------------------------------------------------------------

  private Varargs require(String name) throws LuaError {
    LuaValue module = loaded.get(name);
    if (module != null) {
      return module;
    }
    if (!loading.add(name)) {
      throw new LuaError("require loop at " + name);
    }
    Found found = name.startsWith("#") ? named(name) : library(name);
    try {
      module =
          Dispatch.call(
              state,
              LoadState.interpretedFunction(
                  engine.compile(state, found.name(), found.source()), state.globals()));
    } catch (CompileException e) {
      throw new LuaError(e.getMessage());
    } catch (UnwindThrowable e) {
      throw new LuaError("a module can't yield while loading");
    }
    if (module.isNil()) {
      module = Constants.TRUE;
    }
    loading.remove(name);
    loaded.put(name, module);
    return module;
  }

  private record Found(String name, String source) {}

  /** A library module: {@code lib/utils} is {@code LIB_UTILS} on a {@code lua_library} object. */
  private Found library(String name) throws LuaError {
    String attribute = CLocale.toUpper(name.replace('/', '_').replace('.', '_'));
    AttributeDefinition definition =
        attribute.length() > 31 ? null : db.attributes().lookup(attribute);
    if (definition != null) {
      for (int number : engine.libraries()) {
        MushObject library = db.get(number);
        if (library == null) {
          continue;
        }
        Resolved value = AttributeAccess.getInherited(db, library, definition);
        if (value.script() != null && value.script().language().equals("lua")) {
          return new Found("#" + number + "/" + definition.name(), value.script().source());
        }
      }
    }
    throw new LuaError("module '" + name + "' not found");
  }

  /**
   * {@code #obj/attr}: the executor must be able to read it, and the owner of the object holding it
   * (and of the value) must control the executor, since its code runs as the executor.
   */
  private Found named(String name) throws LuaError {
    int slash = name.indexOf('/');
    MushObject thing = slash < 0 ? null : db.get(CNumbers.atoi(name.substring(1, slash)));
    AttributeDefinition definition =
        slash < 0 ? null : db.attributes().lookup(name.substring(slash + 1));
    if (thing == null || definition == null) {
      throw new LuaError("module '" + name + "' not found");
    }
    MushObject executor = frame.getExecutor();
    Resolved value = AttributeAccess.getInherited(db, thing, definition);
    if (value.script() == null || !value.script().language().equals("lua")) {
      throw new LuaError("module '" + name + "' not found");
    }
    if (AttributeAccess.checkRead(frame, executor, thing, definition, value) != ReadCheck.ALLOWED) {
      throw new LuaError("module '" + name + "': permission denied");
    }
    // the object the code comes from, by atr_pget's rule: a parent's private value is passed over
    MushObject holder = thing;
    AttributeValue stored = holder.getAttribute(definition);
    while (stored == null || (holder != thing && stored.hasFlag(AttributeFlag.PRIVATE))) {
      holder = db.get(holder.getParent());
      stored = holder.getAttribute(definition);
    }
    if (!trusted(holder.getOwner(), executor)
        || (stored.owner() != null && !trusted(stored.owner(), executor))) {
      throw new LuaError("module '" + name + "': its owner doesn't control " + executor.getDbRef());
    }
    return new Found(
        "#" + thing.getDbRef().number() + "/" + definition.name(), value.script().source());
  }

  private boolean trusted(com.github.unchuckable.jmush.model.DbRef owner, MushObject executor) {
    if (owner.equals(executor.getOwner())) {
      return true;
    }
    MushObject author = db.get(owner);
    return author != null && AttributeAccess.controls(frame, author, executor);
  }
}
