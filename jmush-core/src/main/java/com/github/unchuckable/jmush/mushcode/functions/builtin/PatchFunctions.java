package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendTruncating;
import static com.github.unchuckable.jmush.mushcode.functions.MushFunction.ArityMessage.TOO_FEW_ARGUMENTS;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseFillChar;

import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.commons.codec.digest.Crypt;

/**
 * Functions of production's local patches ({@link ProductionPatch}; each exists only with its
 * switch on). The patched source isn't available, so they are built from their descriptions in
 * {@code denver-functions.txt} and can't be checked against the oracle; where a description leaves
 * a case open, the choice made here is marked <em>guess</em> (also listed in DESIGN.md's production
 * patches).
 */
public final class PatchFunctions {

  private PatchFunctions() {
    // static holder class, do not instantiate
  }

  // --- BOOLFIX ---

  /**
   * {@code andbool()} with {@code BOOLFIX}: the arguments are evaluated in order, and evaluation
   * stops at the first false one ({@code xlate}), as vanilla's help claims but its code doesn't do.
   */
  @MushFunction(
      name = "andbool",
      returns = ResultKind.BOOLEAN,
      lazy = true,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS,
      patch = ProductionPatch.BOOLFIX)
  public static Value andbool(ExecutionContext ctx, List<Expression> args) {
    for (Expression arg : args) {
      if (!arg.evaluateExpression(ctx).isTruthy(ctx)) {
        return Value.ofInt(0);
      }
    }
    return Value.ofInt(1);
  }

  /** {@code orbool()} with {@code BOOLFIX}: stops at the first true argument. */
  @MushFunction(
      name = "orbool",
      returns = ResultKind.BOOLEAN,
      lazy = true,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS,
      patch = ProductionPatch.BOOLFIX)
  public static Value orbool(ExecutionContext ctx, List<Expression> args) {
    for (Expression arg : args) {
      if (arg.evaluateExpression(ctx).isTruthy(ctx)) {
        return Value.ofInt(1);
      }
    }
    return Value.ofInt(0);
  }

  // --- ANYOF ---

  /**
   * {@code anyof(a, ...)}: {@code or()} (integers, {@code atoi}) that is 0 if any argument is
   * negative, else 1 if any is non-zero (production-verified: one argument is fine, eleven too,
   * {@code 1.9} is true; the description's "-1" for a negative argument is wrong, it's 0). Guess:
   * no arguments is 0.
   */
  @MushFunction(name = "anyof", returns = ResultKind.BOOLEAN, patch = ProductionPatch.ANYOF)
  public static Value anyof(ExecutionContext ctx, List<Value> args) {
    boolean any = false;
    for (Value arg : args) {
      int n = arg.atoi();
      if (n < 0) {
        return Value.ofInt(0);
      }
      any |= n != 0;
    }
    return Value.ofInt(any ? 1 : 0);
  }

  // --- STRSPN ---

  /**
   * {@code strspn(match, string[, start])}: the 0-based index of the first character of {@code
   * string}, from {@code start} on, that occurs in {@code match} (case-sensitive), or -1.
   * Production-verified: the index counts from the start of {@code string}, a negative start is 0.
   * Guess: ANSI codes are ordinary characters.
   */
  @MushFunction(name = "strspn", minArgs = 2, maxArgs = 3, patch = ProductionPatch.STRSPN)
  public static Value strspn(ExecutionContext ctx, List<Value> args) {
    return span(args, true);
  }

  /**
   * {@code strnspn(match, string[, start])}: like {@link #strspn}, the first character not in it.
   */
  @MushFunction(name = "strnspn", minArgs = 2, maxArgs = 3, patch = ProductionPatch.STRSPN)
  public static Value strnspn(ExecutionContext ctx, List<Value> args) {
    return span(args, false);
  }

  private static Value span(List<Value> args, boolean wanted) {
    String match = args.get(0).asString();
    String string = args.get(1).asString();
    for (int i = startArg(args, 2); i < string.length(); i++) {
      if ((match.indexOf(string.charAt(i)) >= 0) == wanted) {
        return Value.ofInt(i);
      }
    }
    return Value.ofInt(-1);
  }

  /** An optional 0-based start position ({@code atoi}); guess: a negative one is 0. */
  private static int startArg(List<Value> args, int index) {
    return args.size() > index ? Math.max(0, args.get(index).atoi()) : 0;
  }

  // --- POSALL ---

  /**
   * {@code posall(target, search[, start])}: the 0-based positions of every occurrence of {@code
   * search} in {@code target} from {@code start} on, space-separated; empty if none.
   * Production-verified: occurrences don't overlap ({@code posall(aaa,aa)} is {@code 0}), an empty
   * {@code search} finds nothing, a negative start is 0. Guess: ANSI codes are ordinary characters.
   */
  @MushFunction(name = "posall", minArgs = 2, maxArgs = 3, patch = ProductionPatch.POSALL)
  public static Value posall(ExecutionContext ctx, List<Value> args) {
    String target = args.get(0).asString();
    String search = args.get(1).asString();
    StringBuilder out = new StringBuilder();
    if (search.isEmpty()) {
      return Value.of("");
    }
    for (int i = target.indexOf(search, startArg(args, 2));
        i >= 0;
        i = target.indexOf(search, i + search.length())) {
      if (out.length() > 0) {
        appendSafeChar(out, ' ');
      }
      appendTruncating(out, Integer.toString(i));
    }
    return Value.of(out.toString());
  }

  // --- MATCHDELIM ---

  /**
   * {@code matchdelim(string, open, close[, start[, osep]])}: the 0-based positions of the first
   * delimiter pair that closes -- an opener is a character from {@code open}, its closer the {@code
   * close} character at the same index, and only that pair's own characters nest -- separated by
   * {@code osep} (default a space). {@code %} and {@code \\} escape the next character.
   * Production-verified: an opener that never closes is skipped and the search goes on with the
   * next one ({@code matchdelim(<a<b>,<,>)} is {@code 2 4}; {@code a(b(c)d)e} still finds the outer
   * {@code 1 7}); if none closes, the result is the string's length and {@code #-1} ({@code a<bcd}
   * gives {@code 5 #-1}), with no opener at all {@code #-1 #-1}; escapes work; {@code open} and
   * {@code close} of different lengths, and a wrong argument count, have their own messages.
   *
   * <p>Retrying after each unclosed opener makes a pathological string (thousands of unclosed
   * openers) quadratic, as a straightforward C loop would be; bounded by the LBUF length.
   */
  @MushFunction(name = "matchdelim", patch = ProductionPatch.MATCHDELIM)
  public static Value matchdelim(ExecutionContext ctx, List<Value> args) {
    if (args.size() < 3 || args.size() > 5) {
      return Value.of("#-1 FUNCTION (MATCHDELIM) EXPECTS FROM 3 TO 5 ARGUMENTS");
    }
    String string = args.get(0).asString();
    String open = args.get(1).asString();
    String close = args.get(2).asString();
    if (open.length() != close.length()) {
      return Value.of("#-1 DELIMITER STRINGS MUST BE SAME LENGTH");
    }
    String osep = osepArg(args, 4, " ");
    boolean sawOpener = false;
    StringBuilder out = new StringBuilder();
    for (int i = startArg(args, 3); i < string.length(); i++) {
      char c = string.charAt(i);
      if (c == '%' || c == '\\') {
        i++; // the escaped character doesn't count
        continue;
      }
      int kind = open.indexOf(c);
      if (kind < 0) {
        continue;
      }
      sawOpener = true;
      int closeAt = closing(string, i, c, close.charAt(kind));
      if (closeAt >= 0) {
        appendTruncating(out, Integer.toString(i));
        appendSafeSep(out, osep);
        appendTruncating(out, Integer.toString(closeAt));
        return Value.of(out.toString());
      }
    }
    out.append(sawOpener ? Integer.toString(string.length()) : "#-1");
    appendSafeSep(out, osep);
    out.append("#-1");
    return Value.of(out.toString());
  }

  /** Where the opener at {@code openAt} closes, or -1; only {@code opener}/{@code closer} nest. */
  private static int closing(String string, int openAt, char opener, char closer) {
    int depth = 1;
    for (int i = openAt + 1; i < string.length(); i++) {
      char c = string.charAt(i);
      if (c == '%' || c == '\\') {
        i++;
      } else if (c == closer) { // checked first: a pair like "" closes rather than nests
        if (--depth == 0) {
          return i;
        }
      } else if (c == opener) {
        depth++;
      }
    }
    return -1;
  }

  // --- ITERSQ ---

  /**
   * {@code itersq(list, body[, sep])}: {@code iter()} with no output separator -- the results are
   * concatenated.
   */
  @MushFunction(
      name = "itersq",
      lazy = true,
      minArgs = 2,
      maxArgs = 3,
      patch = ProductionPatch.ITERSQ)
  public static Value itersq(ExecutionContext ctx, List<Expression> args) {
    String list = args.get(0).evaluateExpression(ctx).asString();
    char sep = args.size() > 2 ? parseFillChar(args.get(2).evaluateExpression(ctx), ' ') : ' ';
    return ControlFunctions.iterate(ctx, list, sep, args.get(1), "");
  }

  // --- INVOKCTR ---

  /** {@code invokctr()}: the function invocations so far this command, this one included. */
  @MushFunction(name = "invokctr", returns = ResultKind.NUMBER, patch = ProductionPatch.INVOKCTR)
  public static Value invokctr(ExecutionContext ctx) {
    return Value.ofInt(ctx.command().invocationCount());
  }

  /** {@code recurctr()}: the function nesting level, this call included. */
  @MushFunction(name = "recurctr", returns = ResultKind.NUMBER, patch = ProductionPatch.INVOKCTR)
  public static Value recurctr(ExecutionContext ctx) {
    return Value.ofInt(ctx.command().nestingLevel());
  }

  // --- LATTRLIMIT ---

  /**
   * {@code lattrlimit(object[/pattern], start[, max])}: {@code lattr()}'s list from its {@code
   * start}th name (0 is the first) and at most {@code max} names (missing or 0: all the rest), so
   * {@code lattrlimit(obj,0)} is {@code lattr(obj)}. Production-verified: a negative start is 0, a
   * negative max lists nothing, an object that doesn't match answers as {@code lattr()} does.
   */
  @MushFunction(
      name = "lattrlimit",
      returns = ResultKind.LIST,
      minArgs = 2,
      maxArgs = 3,
      patch = ProductionPatch.LATTRLIMIT)
  public static Value lattrlimit(ExecutionContext ctx, List<Value> args) {
    int max = args.size() > 2 ? args.get(2).atoi() : 0;
    return AttributeFunctions.listAttributes(ctx, args.get(0), startArg(args, 1), max);
  }

  // --- CRYPT_FUNCTION ---

  /**
   * {@code crypt(string, salt)}: Unix {@code crypt(3)} as glibc's -- a two-character salt from
   * {@code [./0-9A-Za-z]} gives traditional DES, {@code $1$}/{@code $5$}/{@code $6$} salts MD5,
   * SHA-256 and SHA-512. Production-verified: a salt shorter than two characters is an error, one
   * {@code crypt(3)} refuses gives libxcrypt's failure token {@code *0} (production's library;
   * {@code *1} when the salt itself starts with {@code *0}, so the token never equals the salt).
   */
  @MushFunction(name = "crypt", patch = ProductionPatch.CRYPT_FUNCTION)
  public static Value crypt(ExecutionContext ctx, Value string, Value salt) {
    String s = salt.asString();
    if (s.length() < 2) {
      return Value.of("#-1 SALT MUST BE TWO CHARACTERS");
    }
    try {
      return Value.of(Crypt.crypt(string.asString().getBytes(StandardCharsets.ISO_8859_1), s));
    } catch (IllegalArgumentException e) {
      return Value.of(s.startsWith("*0") ? "*1" : "*0");
    }
  }

  // --- ELOCKSTR ---

  /**
   * {@code elockstr(object, victim, key)}: {@code 1} if {@code victim} passes {@code key} as a lock
   * on {@code object}, which the executor must control. Production-verified (2026-12-03): the key
   * is read as a <em>stored</em> lock -- what a lock attribute holds: {@code #n} dbrefs, attribute
   * keys and their operators, no names -- so a key that doesn't parse that way ({@code me}, {@code
   * *player}, garbage, empty) is C's {@code TRUE_BOOLEXP} and passes everyone; {@code #-1} if the
   * executor doesn't control {@code object}; {@code victim} is matched noisily ("I don't see that
   * here."). Guesses: an unmatched {@code object} is {@code #-1 NOT FOUND} (as {@code elock()}), an
   * unmatched {@code victim} fails any real key, and {@code PASS_LOCKS} isn't honored (the key is
   * evaluated directly, not through {@code could_doit}).
   */
  @MushFunction(name = "elockstr", returns = ResultKind.BOOLEAN, patch = ProductionPatch.ELOCKSTR)
  public static Value elockstr(ExecutionContext ctx, Value object, Value victimName, Value key) {
    MushObject player = ctx.getExecutor();
    MushObject thing = Matching.matchThing(ctx, object.asString());
    if (!MushObject.isGood(thing)) {
      return Value.of(MushErrors.NOT_FOUND);
    }
    if (!AttributeAccess.controls(ctx, player, thing)) {
      return Value.of("#-1");
    }
    MushObject victim = Matching.matchThing(ctx, victimName.asString());
    Boolexp lock = Boolexp.parse(ctx, player, key.asString(), true, message -> {});
    if (lock == null) {
      return Value.ofInt(1);
    }
    if (!MushObject.isGood(victim)) {
      return Value.ofInt(0);
    }
    return Value.ofInt(Locks.eval(ctx, victim, thing, thing, lock) ? 1 : 0);
  }

  // --- FUNCTION_OBJU ---

  /**
   * {@code obju(evaluator, obj/attr, args...)}: {@code u()}'s attribute, found and read-checked as
   * the executor, evaluated as {@code evaluator} -- under {@code objeval()}'s rules: the same owner
   * or a Wizard, never God, else the executor itself -- with the enactor unchanged, and the {@code
   * %q} registers restored afterwards, as {@code ulocal()}. Production-verified (2026-12-03): all
   * of that, plus {@code #-1 TOO FEW ARGUMENTS} below two arguments and {@code ""} for a missing
   * object or attribute. Guess: {@code evaluator} is matched noisily, as {@code objeval()} does.
   */
  @MushFunction(
      name = "obju",
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS,
      patch = ProductionPatch.FUNCTION_OBJU)
  public static Value obju(ExecutionContext ctx, List<Value> args) {
    MushObject as =
        ControlFunctions.evaluator(ctx, Matching.matchThing(ctx, args.get(0).asString()));
    CommandState state = ctx.command();
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    try {
      return AttributeFunctions.callAttribute(
          ctx, args.get(1).asString(), as, args.subList(2, args.size()));
    } finally {
      state.restoreRegisters(saved);
    }
  }

  // --- TELEXIT ---

  /**
   * {@code telexit(exit, loc)}: moves an exit the executor controls to a room it controls, as the
   * description says (the exit leaves its old room's exit list for the new one's, newest first).
   * Production-verified: two arguments exactly, and {@code #-1 NOT FOUND} without a message for an
   * exit that doesn't match ({@code #-1}). Guesses: both are matched quietly as the executor, an
   * unmatched room is {@code #-1 NOT FOUND} too, a non-exit {@code #-1 NOT AN EXIT}, a non-room
   * {@code #-1 NOT A ROOM}, no control of either {@code #-1 PERMISSION DENIED}, and success returns
   * nothing and tells no one.
   */
  @MushFunction(name = "telexit", patch = ProductionPatch.TELEXIT)
  public static Value telexit(ExecutionContext ctx, Value exitName, Value locName) {
    MushObject player = ctx.getExecutor();
    MushObject exit = ObjectMatching.match(ctx, player, exitName.asString());
    if (exit == null) {
      return Value.of(MushErrors.NOT_FOUND);
    }
    if (exit.getType() != ObjectType.EXIT) {
      return Value.of("#-1 NOT AN EXIT");
    }
    MushObject loc = ObjectMatching.match(ctx, player, locName.asString());
    if (loc == null) {
      return Value.of(MushErrors.NOT_FOUND);
    }
    if (loc.getType() != ObjectType.ROOM) {
      return Value.of("#-1 NOT A ROOM");
    }
    if (!AttributeAccess.controls(ctx, player, exit)
        || !AttributeAccess.controls(ctx, player, loc)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    Locations.moveExit(ctx.database(), exit, loc);
    return Value.of("");
  }
}
