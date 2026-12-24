package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendElement;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.list2arr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitList;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.List;

/**
 * Vector math: {@code vadd}, {@code vsub}, {@code vmul}, {@code vdot}, {@code vmag}, {@code vunit},
 * {@code vdim} ({@code functions.c}'s {@code handle_vectors} and friends). Vectors are
 * separator-delimited lists; elements are read with C's lenient {@code aton} and results written
 * with {@code fval} ({@link Value#ofDouble}).
 */
public final class VectorFunctions {

  private VectorFunctions() {
    // static provider class, do not instantiate
  }

  private enum Operation {
    ADD,
    SUB,
    MUL,
    DOT
  }

  /** {@code vadd(v1, v2[, sep[, osep]])}: the element-wise sum. */
  @MushFunction(name = "vadd", minArgs = 2, maxArgs = 4)
  public static Value vadd(ExecutionContext ctx, List<Value> args) {
    return handleVectors(args, Operation.ADD);
  }

  /** {@code vsub(v1, v2[, sep[, osep]])}: the element-wise difference. */
  @MushFunction(name = "vsub", minArgs = 2, maxArgs = 4)
  public static Value vsub(ExecutionContext ctx, List<Value> args) {
    return handleVectors(args, Operation.SUB);
  }

  /**
   * {@code vmul(v1, v2[, sep[, osep]])}: the element-wise product -- or, with a one-element vector
   * on either side, scalar multiplication (not a dot product: that's {@link #vdot}).
   */
  @MushFunction(name = "vmul", minArgs = 2, maxArgs = 4)
  public static Value vmul(ExecutionContext ctx, List<Value> args) {
    return handleVectors(args, Operation.MUL);
  }

  /** {@code vdot(v1, v2[, sep[, osep]])}: the dot product, a single number. */
  @MushFunction(name = "vdot", returns = ResultKind.NUMBER, minArgs = 2, maxArgs = 4)
  public static Value vdot(ExecutionContext ctx, List<Value> args) {
    return handleVectors(args, Operation.DOT);
  }

  /**
   * {@code handle_vectors}: nothing if either vector is empty, {@code #-1 VECTORS MUST BE SAME
   * DIMENSIONS} if their lengths differ (except a scalar in {@code vmul}).
   */
  private static Value handleVectors(List<Value> args, Operation op) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    String first = args.get(0).asString();
    String second = args.get(1).asString();
    if (first.isEmpty() || second.isEmpty()) {
      return Value.of("");
    }
    double[] v1 = numbers(first, sep);
    double[] v2 = numbers(second, sep);
    int n = v1.length;
    int m = v2.length;
    if (n != m && !(op == Operation.MUL && (n == 1 || m == 1))) {
      return Value.of("#-1 VECTORS MUST BE SAME DIMENSIONS");
    }
    if (op == Operation.DOT) {
      double sum = 0;
      for (int i = 0; i < n; i++) {
        sum += v1[i] * v2[i];
      }
      return Value.ofDouble(sum);
    }
    StringBuilder out = new StringBuilder();
    int length = op == Operation.MUL && n == 1 ? m : n;
    for (int i = 0; i < length; i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      double result =
          switch (op) {
            case ADD -> v1[i] + v2[i];
            case SUB -> v1[i] - v2[i];
            default -> n == 1 ? v2[i] * v1[0] : m == 1 ? v1[i] * v2[0] : v1[i] * v2[i];
          };
      appendSafeStr(out, Value.ofDouble(result).asString());
    }
    return Value.of(out.toString());
  }

  /** {@code vmag(v[, sep])}: the length; {@code 0} for a zero vector, nothing for an empty one. */
  @MushFunction(name = "vmag", returns = ResultKind.NUMBER, minArgs = 1, maxArgs = 2)
  public static Value vmag(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    String vector = args.get(0).asString();
    if (vector.isEmpty()) {
      return Value.of("");
    }
    double squares = sumOfSquares(numbers(vector, sep));
    return squares > 0 ? Value.ofDouble(Math.sqrt(squares)) : Value.of("0");
  }

  /**
   * {@code vunit(v[, sep[, osep]])}: {@code v} scaled to length 1; {@code #-1 CAN'T MAKE UNIT
   * VECTOR FROM ZERO-LENGTH VECTOR} for a zero vector, nothing for an empty one.
   */
  @MushFunction(name = "vunit", minArgs = 1, maxArgs = 3)
  public static Value vunit(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    String osep = osepArg(args, 2, String.valueOf(sep));
    String vector = args.get(0).asString();
    if (vector.isEmpty()) {
      return Value.of("");
    }
    double[] v = numbers(vector, sep);
    double squares = sumOfSquares(v);
    if (squares <= 0) {
      return Value.of("#-1 CAN'T MAKE UNIT VECTOR FROM ZERO-LENGTH VECTOR");
    }
    double length = Math.sqrt(squares);
    StringBuilder out = new StringBuilder();
    for (double x : v) {
      appendElement(out, osep, Value.ofDouble(x / length).asString());
    }
    return Value.of(out.toString());
  }

  /** {@code vdim(v[, sep])}: the number of elements; {@code 0} with no argument at all. */
  @MushFunction(name = "vdim", returns = ResultKind.NUMBER)
  public static Value vdim(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("0");
    }
    // C answers the no-argument case before its range check, so the message says "1 OR 2"
    checkArgRange("VDIM", args, 1, 2);
    char sep = sepArg(args, 1);
    return Value.ofInt(splitList(args.get(0).asString(), sep).size());
  }

  /** {@code list2arr} + {@code aton}: the elements as numbers. */
  private static double[] numbers(String list, char sep) {
    List<String> tokens = list2arr(list, sep);
    double[] values = new double[tokens.size()];
    for (int i = 0; i < values.length; i++) {
      values[i] = CNumbers.atof(tokens.get(i));
    }
    return values;
  }

  private static double sumOfSquares(double[] v) {
    double sum = 0;
    for (double x : v) {
      sum += x * x;
    }
    return sum;
  }
}
