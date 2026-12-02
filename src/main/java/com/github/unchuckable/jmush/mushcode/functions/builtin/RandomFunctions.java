package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.LBUF_SIZE_MINUS_ONE;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Random functions: {@code rand}, {@code die}, {@code lrand}, {@code shuffle}, {@code scramble}.
 * Their randomness is the database's Java generator ({@code Database.random()}) rather than C's
 * {@code random()}/{@code makerandom()}; what's observable -- uniform values in C's ranges, uniform
 * permutations, and C's argument handling and output -- is the same.
 */
public final class RandomFunctions {

  private RandomFunctions() {
    // static provider class, do not instantiate
  }

  private static RandomGenerator random(ExecutionContext ctx) {
    return ctx.database().random();
  }

  /** {@code rand(n)}: a number from 0 to {@code n}-1; {@code 0} when {@code n} is below 1. */
  @MushFunction(name = "rand")
  public static Value rand(ExecutionContext ctx, Value n) {
    int num = n.atoi();
    return num < 1 ? Value.ofInt(0) : Value.ofInt(random(ctx).nextInt(num));
  }

  /**
   * {@code die(n, sides)}: the sum of {@code n} rolls of a {@code sides}-sided die. {@code 0} for
   * no dice or no sides, {@code #-1 NUMBER OUT OF RANGE} for fewer than 0 or more than 100 dice.
   */
  @MushFunction(name = "die")
  public static Value die(ExecutionContext ctx, Value count, Value sides) {
    int n = count.atoi();
    int die = sides.atoi();
    if (n == 0 || die <= 0) {
      return Value.ofInt(0);
    }
    if (n < 1 || n > 100) {
      return Value.of("#-1 NUMBER OUT OF RANGE");
    }
    int total = 0;
    for (int i = 0; i < n; i++) {
      total += random(ctx).nextInt(die) + 1;
    }
    return Value.ofInt(total);
  }

  // C's LBUF_SIZE: lrand() makes at most this many numbers
  private static final int MAX_TIMES = 8000;

  /**
   * {@code lrand(low, high, times[, osep])}: {@code times} numbers from {@code low} to {@code
   * high}, joined by {@code osep}; empty for no numbers or {@code high < low}. As in C, a negative
   * result prints as its unsigned 32-bit wrap ({@code lrand(-1,0,1)} gives {@code 4294967295} or
   * {@code 0}) unless {@code low == high}. Numbers are cut digit by digit at the buffer's end, as
   * C's {@code safe_ltos}.
   */
  @MushFunction(name = "lrand", minArgs = 3, maxArgs = 4)
  public static Value lrand(ExecutionContext ctx, List<Value> args) {
    String osep = osepArg(args, 3, " ");
    int times = Math.min(args.get(2).atoi(), MAX_TIMES);
    int low = args.get(0).atoi();
    int high = args.get(1).atoi();
    if (times < 1 || high < low) {
      return Value.of("");
    }
    long range = (long) high - low + 1;
    RandomGenerator random = random(ctx);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < times; i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      // C adds an unsigned offset, so a value below 0 prints as its 32-bit unsigned wrap; only the
      // low == high branch prints the bottom signed
      String digits =
          range == 1
              ? Integer.toString(low)
              : Long.toString(Integer.toUnsignedLong(low + (int) random.nextLong(range)));
      for (int k = 0; k < digits.length() && out.length() < LBUF_SIZE_MINUS_ONE; k++) {
        out.append(digits.charAt(k));
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code shuffle(list[, sep[, osep]])}: the elements in random order. An empty or missing list
   * gives nothing before the argument count is even checked, as in C.
   */
  @MushFunction(name = "shuffle")
  public static Value shuffle(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      return Value.of("");
    }
    checkArgRange("SHUFFLE", args, 1, 3);
    char sep = sepArg(args, 1);
    String osep = args.size() < 3 ? String.valueOf(sep) : osepArg(args, 2, " ");
    List<String> words = splitTokens(trimSpaceSep(args.get(0).asString(), sep), sep);
    RandomGenerator random = random(ctx);
    for (int i = words.size() - 1; i > 0; i--) {
      int j = random.nextInt(i + 1);
      String t = words.get(i);
      words.set(i, words.get(j));
      words.set(j, t);
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < words.size(); i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      BuiltinSupport.appendSafeStr(out, words.get(i));
    }
    return Value.of(out.toString());
  }

  /** {@code scramble(string)}: its characters in random order. */
  @MushFunction(name = "scramble")
  public static Value scramble(ExecutionContext ctx, Value string) {
    char[] chars = string.asString().toCharArray();
    RandomGenerator random = random(ctx);
    for (int i = chars.length - 1; i > 0; i--) {
      int j = random.nextInt(i + 1);
      char t = chars[i];
      chars[i] = chars[j];
      chars[j] = t;
    }
    return Value.of(new String(chars));
  }
}
