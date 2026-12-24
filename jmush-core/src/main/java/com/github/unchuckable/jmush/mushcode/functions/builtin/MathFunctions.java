package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.MushFunction.ArityMessage.TOO_FEW_ARGUMENTS;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.List;

/**
 * Arithmetic, comparison and boolean functions from {@code functions.c}/{@code funceval.c}.
 *
 * <p>Three numeric coercions appear here and must not be mixed up (see {@link Value}): {@link
 * Value#aton()} ({@code atof}, the floating-point functions), {@link Value#atoi()} (C {@code int}
 * truncation, wrapping at 32 bits -- {@code div}/{@code mod}/{@code inc}/the bitwise functions, all
 * of which therefore compute in Java {@code int} so overflow wraps exactly like the C server, e.g.
 * oracle-verified {@code inc(2147483647)} is {@code -2147483648}), and {@link Value#isTruthy}
 * ({@code xlate()}, the {@code *bool} functions).
 */
public final class MathFunctions {

  private MathFunctions() {
    // static provider class, do not instantiate
  }

  @MushFunction(
      name = "add",
      returns = ResultKind.NUMBER,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value add(ExecutionContext ctx, List<Value> args) {
    double sum = args.get(0).aton();
    for (int i = 1; i < args.size(); i++) {
      sum += args.get(i).aton();
    }
    return Value.ofDouble(sum);
  }

  @MushFunction(name = "sub", returns = ResultKind.NUMBER)
  public static Value sub(ExecutionContext ctx, Value a, Value b) {
    return Value.ofDouble(a.aton() - b.aton());
  }

  @MushFunction(name = "abs", returns = ResultKind.NUMBER)
  public static Value abs(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.abs(a.aton()));
  }

  @MushFunction(
      name = "mul",
      returns = ResultKind.NUMBER,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value mul(ExecutionContext ctx, List<Value> args) {
    double product = args.get(0).aton();
    for (int i = 1; i < args.size(); i++) {
      product *= args.get(i).aton();
    }
    return Value.ofDouble(product);
  }

  @MushFunction(name = "div", returns = ResultKind.NUMBER)
  public static Value div(ExecutionContext ctx, Value a, Value b) {
    int divisor = b.atoi();
    if (divisor == 0) {
      return Value.of(MushErrors.DIVIDE_BY_ZERO);
    }
    return Value.ofInt(a.atoi() / divisor);
  }

  @MushFunction(name = "fdiv", returns = ResultKind.NUMBER)
  public static Value fdiv(ExecutionContext ctx, Value a, Value b) {
    double divisor = b.aton();
    if (divisor == 0) {
      return Value.of(MushErrors.DIVIDE_BY_ZERO);
    }
    return Value.ofDouble(a.aton() / divisor);
  }

  @MushFunction(name = "mod", returns = ResultKind.NUMBER)
  public static Value mod(ExecutionContext ctx, Value a, Value b) {
    int divisor = b.atoi();
    if (divisor == 0) {
      divisor = 1;
    }
    return Value.ofInt(a.atoi() % divisor);
  }

  @MushFunction(name = "inc", returns = ResultKind.NUMBER)
  public static Value inc(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.atoi() + 1);
  }

  @MushFunction(name = "dec", returns = ResultKind.NUMBER)
  public static Value dec(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.atoi() - 1);
  }

  @MushFunction(name = "sign", returns = ResultKind.NUMBER)
  public static Value sign(ExecutionContext ctx, Value a) {
    double num = a.aton();
    return Value.ofInt(num < 0 ? -1 : num > 0 ? 1 : 0);
  }

  // max()/min() seed with the first argument and then compare against *every* argument, first
  // included, with a strict </> -- kept literally so NaN handling matches C's.
  @MushFunction(
      name = "max",
      returns = ResultKind.NUMBER,
      minArgs = 1,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value max(ExecutionContext ctx, List<Value> args) {
    double max = args.get(0).aton();
    for (Value arg : args) {
      double val = arg.aton();
      max = (max < val) ? val : max;
    }
    return Value.ofDouble(max);
  }

  @MushFunction(
      name = "min",
      returns = ResultKind.NUMBER,
      minArgs = 1,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value min(ExecutionContext ctx, List<Value> args) {
    double min = args.get(0).aton();
    for (Value arg : args) {
      double val = arg.aton();
      min = (min > val) ? val : min;
    }
    return Value.ofDouble(min);
  }

  @MushFunction(name = "trunc", returns = ResultKind.NUMBER)
  public static Value trunc(ExecutionContext ctx, Value a) {
    double x = a.aton();
    return Value.ofDouble(x >= 0 ? Math.floor(x) : Math.ceil(x));
  }

  @MushFunction(name = "floor", returns = ResultKind.NUMBER)
  public static Value floor(ExecutionContext ctx, Value a) {
    return Value.of(formatRounded(Math.floor(a.aton()), 0));
  }

  @MushFunction(name = "ceil", returns = ResultKind.NUMBER)
  public static Value ceil(ExecutionContext ctx, Value a) {
    return Value.of(formatRounded(Math.ceil(a.aton()), 0));
  }

  /** Places outside 1-6 (including garbage, via {@code atoi}) round to an integer. */
  @MushFunction(name = "round", returns = ResultKind.NUMBER)
  public static Value round(ExecutionContext ctx, Value a, Value places) {
    int decimals = places.atoi();
    return Value.of(formatRounded(a.aton(), decimals >= 1 && decimals <= 6 ? decimals : 0));
  }

  /**
   * {@code floor()}/{@code ceil()}/{@code round()}'s shared output path in C: {@code
   * fp_check_weird()} (NaN/infinity spelled out; zero and denormals folded to plain {@code 0.0}),
   * then {@code printf("%.Nf")} -- <em>without</em> {@code fval()}'s trailing-zero stripping, so
   * {@code round(1,2)} is {@code 1.00} -- and finally only an exact {@code "-0"} fixed up to {@code
   * "0"} ({@code round(-0.04,1)} stays {@code -0.0}, oracle-verified).
   */
  private static String formatRounded(double x, int decimals) {
    if (Double.isNaN(x)) {
      return "NaN";
    }
    if (Double.isInfinite(x)) {
      return x < 0 ? "-Inf" : "Inf";
    }
    if (Math.abs(x) < Double.MIN_NORMAL) {
      x = 0.0;
    }
    String formatted = Value.formatFixed(x, decimals);
    return formatted.equals("-0") ? "0" : formatted;
  }

  @MushFunction(name = "pi", returns = ResultKind.NUMBER)
  public static Value pi(ExecutionContext ctx) {
    return Value.of("3.141592654");
  }

  @MushFunction(name = "e", returns = ResultKind.NUMBER)
  public static Value e(ExecutionContext ctx) {
    return Value.of("2.718281828");
  }

  @MushFunction(name = "sqrt", returns = ResultKind.NUMBER)
  public static Value sqrt(ExecutionContext ctx, Value a) {
    double val = a.aton();
    if (val < 0) {
      return Value.of("#-1 SQUARE ROOT OF NEGATIVE");
    }
    return Value.ofDouble(Math.sqrt(val));
  }

  @MushFunction(name = "power", returns = ResultKind.NUMBER)
  public static Value power(ExecutionContext ctx, Value base, Value exponent) {
    double val1 = base.aton();
    double val2 = exponent.aton();
    if (val1 < 0) {
      return Value.of("#-1 POWER OF NEGATIVE");
    }
    return Value.ofDouble(Math.pow(val1, val2));
  }

  @MushFunction(name = "exp", returns = ResultKind.NUMBER)
  public static Value exp(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.exp(a.aton()));
  }

  @MushFunction(name = "ln", returns = ResultKind.NUMBER)
  public static Value ln(ExecutionContext ctx, Value a) {
    double val = a.aton();
    if (!(val > 0)) {
      return Value.of("#-1 LN OF NEGATIVE OR ZERO");
    }
    return Value.ofDouble(Math.log(val));
  }

  /** Base defaults to 10. Note C's message here is "DIVISION", unlike div()'s "DIVIDE". */
  @MushFunction(name = "log", returns = ResultKind.NUMBER, minArgs = 1, maxArgs = 2)
  public static Value log(ExecutionContext ctx, List<Value> args) {
    double val = args.get(0).aton();
    double base = args.size() == 2 ? args.get(1).aton() : 10;
    if (val <= 0 || base <= 0) {
      return Value.of("#-1 LOG OF NEGATIVE OR ZERO");
    }
    if (base == 1) {
      return Value.of("#-1 DIVISION BY ZERO");
    }
    return Value.ofDouble(Math.log(val) / Math.log(base));
  }

  @MushFunction(name = "sin", returns = ResultKind.NUMBER)
  public static Value sin(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.sin(a.aton()));
  }

  @MushFunction(name = "cos", returns = ResultKind.NUMBER)
  public static Value cos(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.cos(a.aton()));
  }

  @MushFunction(name = "tan", returns = ResultKind.NUMBER)
  public static Value tan(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.tan(a.aton()));
  }

  @MushFunction(name = "asin", returns = ResultKind.NUMBER)
  public static Value asin(ExecutionContext ctx, Value a) {
    double val = a.aton();
    if (val < -1 || val > 1) {
      return Value.of("#-1 ASIN ARGUMENT OUT OF RANGE");
    }
    return Value.ofDouble(Math.asin(val));
  }

  @MushFunction(name = "acos", returns = ResultKind.NUMBER)
  public static Value acos(ExecutionContext ctx, Value a) {
    double val = a.aton();
    if (val < -1 || val > 1) {
      return Value.of("#-1 ACOS ARGUMENT OUT OF RANGE");
    }
    return Value.ofDouble(Math.acos(val));
  }

  @MushFunction(name = "atan", returns = ResultKind.NUMBER)
  public static Value atan(ExecutionContext ctx, Value a) {
    return Value.ofDouble(Math.atan(a.aton()));
  }

  /**
   * Integer coordinates (atoi), distance rounded to the nearest integer. The {@code List} shape
   * with a fixed count stands in for a four-/six-parameter {@code MushFunctionN} that doesn't
   * exist; the lone-empty-argument collapse it implies can't change the outcome of a wrong count.
   */
  @MushFunction(name = "dist2d", returns = ResultKind.NUMBER, minArgs = 4, maxArgs = 4)
  public static Value dist2d(ExecutionContext ctx, List<Value> args) {
    return Value.ofInt(
        roundedDistance(
            args.get(0).atoi() - args.get(2).atoi(), args.get(1).atoi() - args.get(3).atoi()));
  }

  @MushFunction(name = "dist3d", returns = ResultKind.NUMBER, minArgs = 6, maxArgs = 6)
  public static Value dist3d(ExecutionContext ctx, List<Value> args) {
    return Value.ofInt(
        roundedDistance(
            args.get(0).atoi() - args.get(3).atoi(),
            args.get(1).atoi() - args.get(4).atoi(),
            args.get(2).atoi() - args.get(5).atoi()));
  }

  /**
   * C's {@code (int)(sqrt(r) + 0.5)}, with each {@code d * d} squared in (wrapping) {@code int}.
   */
  private static int roundedDistance(int... deltas) {
    double r = 0;
    for (int d : deltas) {
      r += (double) (d * d);
    }
    return (int) (Math.sqrt(r) + 0.5);
  }

  // shl/shr/band/bor/bnand: C int operators; Java's int shifts mask the count to 5 bits exactly
  // like x86 does (oracle-verified shl(1,33) is 2, shl(1,-1) is -2147483648).

  @MushFunction(name = "shl", returns = ResultKind.NUMBER)
  public static Value shl(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.atoi() << b.atoi());
  }

  @MushFunction(name = "shr", returns = ResultKind.NUMBER)
  public static Value shr(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.atoi() >> b.atoi());
  }

  @MushFunction(name = "band", returns = ResultKind.NUMBER)
  public static Value band(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.atoi() & b.atoi());
  }

  @MushFunction(name = "bor", returns = ResultKind.NUMBER)
  public static Value bor(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.atoi() | b.atoi());
  }

  @MushFunction(name = "bnand", returns = ResultKind.NUMBER)
  public static Value bnand(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.atoi() & ~b.atoi());
  }

  @MushFunction(name = "eq", returns = ResultKind.BOOLEAN)
  public static Value eq(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() == b.aton() ? 1 : 0);
  }

  @MushFunction(name = "neq", returns = ResultKind.BOOLEAN)
  public static Value neq(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() != b.aton() ? 1 : 0);
  }

  @MushFunction(name = "gt", returns = ResultKind.BOOLEAN)
  public static Value gt(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() > b.aton() ? 1 : 0);
  }

  @MushFunction(name = "gte", returns = ResultKind.BOOLEAN)
  public static Value gte(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() >= b.aton() ? 1 : 0);
  }

  @MushFunction(name = "lt", returns = ResultKind.BOOLEAN)
  public static Value lt(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() < b.aton() ? 1 : 0);
  }

  @MushFunction(name = "lte", returns = ResultKind.BOOLEAN)
  public static Value lte(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(a.aton() <= b.aton() ? 1 : 0);
  }

  // and/or/xor/not truncate with atoi() (so "0.5" and "abc" are false); the *bool variants and t()
  // use xlate() instead (so they're true). See Value#isTruthy.

  @MushFunction(
      name = "and",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value and(ExecutionContext ctx, List<Value> args) {
    for (Value arg : args) {
      if (arg.atoi() == 0) {
        return Value.ofInt(0);
      }
    }
    return Value.ofInt(1);
  }

  @MushFunction(
      name = "or",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value or(ExecutionContext ctx, List<Value> args) {
    for (Value arg : args) {
      if (arg.atoi() != 0) {
        return Value.ofInt(1);
      }
    }
    return Value.ofInt(0);
  }

  @MushFunction(
      name = "xor",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value xor(ExecutionContext ctx, List<Value> args) {
    boolean result = false;
    for (Value arg : args) {
      result ^= arg.atoi() != 0;
    }
    return Value.ofInt(result ? 1 : 0);
  }

  @MushFunction(name = "not", returns = ResultKind.BOOLEAN)
  public static Value not(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.atoi() == 0 ? 1 : 0);
  }

  @MushFunction(
      name = "andbool",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value andbool(ExecutionContext ctx, List<Value> args) {
    for (Value arg : args) {
      if (!arg.isTruthy(ctx)) {
        return Value.ofInt(0);
      }
    }
    return Value.ofInt(1);
  }

  @MushFunction(
      name = "orbool",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value orbool(ExecutionContext ctx, List<Value> args) {
    for (Value arg : args) {
      if (arg.isTruthy(ctx)) {
        return Value.ofInt(1);
      }
    }
    return Value.ofInt(0);
  }

  @MushFunction(
      name = "xorbool",
      returns = ResultKind.BOOLEAN,
      minArgs = 2,
      arityMessage = TOO_FEW_ARGUMENTS)
  public static Value xorbool(ExecutionContext ctx, List<Value> args) {
    boolean result = false;
    for (Value arg : args) {
      result ^= arg.isTruthy(ctx);
    }
    return Value.ofInt(result ? 1 : 0);
  }

  @MushFunction(name = "notbool", returns = ResultKind.BOOLEAN)
  public static Value notbool(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.isTruthy(ctx) ? 0 : 1);
  }

  @MushFunction(name = "t", returns = ResultKind.BOOLEAN)
  public static Value t(ExecutionContext ctx, Value a) {
    return Value.ofInt(a.isTruthy(ctx) ? 1 : 0);
  }

  /**
   * {@code ncomp(a, b)}: {@code -1}, {@code 0} or {@code 1} comparing the numbers ({@code aton}).
   */
  @MushFunction(name = "ncomp", returns = ResultKind.NUMBER)
  public static Value ncomp(ExecutionContext ctx, Value a, Value b) {
    double x = a.aton();
    double y = b.aton();
    return Value.ofInt(x == y ? 0 : x < y ? -1 : 1);
  }
}
