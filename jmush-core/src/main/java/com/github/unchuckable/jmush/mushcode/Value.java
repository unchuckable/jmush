package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Immutable wrapper around mushcode's string-typed values -- matching the C reference, where every
 * function call parses string input and formats string output; there is no persistent typed value
 * between calls. Construction only via the static {@code of*} factories; consumption via {@link
 * #asString} and C's lenient number readers ({@link #atoi}, {@link #aton}), parsed on demand.
 *
 * <p>Also implements {@link Expression} directly, evaluating to itself: a {@code Value} already
 * *is* a constant expression (a literal), so there's no need for a separate wrapper node -- {@code
 * Value.of("x")} can be used anywhere an {@code Expression} is expected, e.g. as a {@code
 * ConcatExpression}/{@code FunctionExpression} child.
 *
 * <p>Two values are {@link #equals equal} when their text is: mushcode has no other identity. The
 * shared instances below are only an allocation saving, so never compare values with {@code ==}.
 *
 * <p>{@link ListValue}, the only subclass, also remembers the elements a listing function found.
 */
public sealed class Value implements Expression permits ListValue {

  private final String value;

  /**
   * Shared instances for the empty string and small integers -- the values evaluation produces most
   * (empty arguments, unset registers, counters, booleans). Sharing is safe: a {@code Value} is
   * immutable.
   */
  private static final Value EMPTY = new Value("");

  private static final int SMALL_INT_MIN = -128;
  private static final int SMALL_INT_MAX = 1024;
  private static final Value[] SMALL_INTS = new Value[SMALL_INT_MAX - SMALL_INT_MIN + 1];

  static {
    for (int i = SMALL_INT_MIN; i <= SMALL_INT_MAX; i++) {
      Value cached = new Value(Integer.toString(i));
      SMALL_INTS[i - SMALL_INT_MIN] = cached;
    }
  }

  public static Value of(String value) {
    return value.isEmpty() ? EMPTY : new Value(value);
  }

  public static Value ofInt(long value) {
    if (value >= SMALL_INT_MIN && value <= SMALL_INT_MAX) {
      return SMALL_INTS[(int) value - SMALL_INT_MIN];
    }
    Value result = new Value(Long.toString(value));
    return result;
  }

  public static Value ofDouble(double value) {
    return new Value(formatDouble(value));
  }

  /**
   * Shared {@code #n} values by dbref number, filled on first use: object functions and {@code
   * %#}/{@code %!} return the same few dbrefs over and over. The table grows by doubling to the
   * highest dbref asked for, up to {@link Database#MAX_DBREF}; a write lost to a race only costs a
   * later allocation, and {@code Value}'s final field makes a racy read safe.
   */
  private static volatile Value[] dbrefs = new Value[256];

  private static final Value NOTHING = new Value("#-1");

  public static Value ofDbRef(DbRef value) {
    return ofDbRef(value.number());
  }

  /** {@link #ofDbRef(DbRef)} by number, without a {@code DbRef}. */
  public static Value ofDbRef(int number) {
    Value[] table = dbrefs;
    if (number >= 0 && number < table.length) {
      Value cached = table[number];
      if (cached == null) {
        cached = new Value("#" + number);
        table[number] = cached;
      }
      return cached;
    }
    if (number == -1) {
      return NOTHING;
    }
    if (number < 0 || number > Database.MAX_DBREF) {
      return new Value("#" + number);
    }
    return growAndGet(number);
  }

  /**
   * {@code text[start, end)} as a value, for list elements: the shared instance if it reads exactly
   * as {@link #ofDbRef(int)} would print it, without a string for it. A number past the table is
   * left alone, so that text naming huge dbrefs can't make the table grow.
   */
  public static Value ofElement(String text, int start, int end) {
    int digits = end - start - 1;
    // 8 digits hold MAX_DBREF; "#007" isn't what #7 prints
    if (digits >= 1
        && digits <= 8
        && text.charAt(start) == '#'
        && (digits == 1 || text.charAt(start + 1) != '0')) {
      int number = 0;
      int i = start + 1;
      for (; i < end; i++) {
        int digit = text.charAt(i) - '0';
        if (digit < 0 || digit > 9) {
          break;
        }
        number = number * 10 + digit;
      }
      if (i == end && number < dbrefs.length) {
        return ofDbRef(number);
      }
    }
    return of(text.substring(start, end));
  }

  private static synchronized Value growAndGet(int number) {
    Value[] table = dbrefs;
    if (number >= table.length) {
      int size = table.length;
      while (size <= number) {
        size *= 2;
      }
      table = Arrays.copyOf(table, Math.min(size, Database.MAX_DBREF + 1));
      dbrefs = table;
    }
    Value cached = new Value("#" + number);
    table[number] = cached;
    return cached;
  }

  Value(String value) {
    this.value = value;
  }

  public final String asString() {
    return value;
  }

  /**
   * Matches {@code functions.c}'s {@code aton()} (which is {@code atof} when compiled with {@code
   * FLOATING_POINTS}, as production is): parses the longest leading numeric prefix and defaults to
   * {@code 0.0} on anything that doesn't even start looking like a number -- never throws. There is
   * no strict floating-point accessor: C's arithmetic functions (e.g. {@code add()}/{@code sub()})
   * are all this lenient, oracle-verified (e.g. {@code add(12abc,3)} -> {@code 15}, {@code
   * add(abc,3)} -> {@code 3}).
   */
  public double aton() {
    return CNumbers.atof(value);
  }

  /**
   * Matches the C library {@code atoi()} that many comparison/logical functions (e.g. {@code
   * and()}/{@code or()}/{@code not()}) truncate their arguments through: leading-integer-prefix
   * only, stopping at the first non-digit (notably {@code '.'} -- no float parsing), defaulting to
   * {@code 0} on anything that doesn't start looking like an integer -- never throws. Deliberately
   * separate from {@link #aton()} (which parses floats): the two disagree on fractional-only input,
   * oracle-verified (e.g. {@code not(0.5)} -> {@code 1}, since {@code atoi("0.5")} is {@code 0}, a
   * different result than {@code aton("0.5") != 0} would give).
   *
   * <p>Overflow follows the reference server's glibc/LP64 {@code atoi} exactly, i.e. {@code (int)
   * strtol(s)}: the digits are read as a 64-bit {@code long}, saturating at {@link
   * Long#MAX_VALUE}/{@link Long#MIN_VALUE} if out of range, then truncated to a 32-bit {@code int}.
   * So large inputs wrap rather than clamp -- oracle-verified {@code space(4294967298)} is 2
   * spaces, {@code space(999999999999)} is 1 (wraps negative), {@code space(99999999999999999999)}
   * is 1 ({@code LONG_MAX} truncates to {@code -1}), and {@code mid(abcdef,4294967297,2)} is {@code
   * bc} (start wraps to 1).
   */
  public int atoi() {
    return CNumbers.atoi(value);
  }

  /**
   * Matches {@code functions.c}'s {@code xlate()} -- the "is this MUSH-boolean-true" check used by
   * {@code ifelse()}/{@code nonzero()} (and, in the reference source, the lazy {@code land()}/
   * {@code lor()} short-circuit family, not yet ported here). Deliberately distinct from {@link
   * #atoi} truncation: a non-numeric string is falsy under {@code atoi} (truncates to {@code 0},
   * e.g. {@code not(abc)} -> {@code 1}) but *truthy* under {@code xlate} (oracle-verified, e.g.
   * {@code ifelse(abc,yes,no)} -> {@code yes}, {@code ifelse(0.5,yes,no)} -> {@code yes} since
   * {@code "0.5"} isn't a plain integer). C's rule, with its {@code atoi} (so values wrap to 32
   * bits): a first character {@code #} -- checked before any trimming -- followed by an integer is
   * true iff that integer is {@code >= 0} ({@code #99999999999999999999} wraps to {@code -1}:
   * false); other {@code #} text is true except {@code "#-1 ..."}, the usual failure result.
   * Otherwise surrounding spaces go; empty is false, an integer is true iff it isn't {@code 0}
   * after wrapping ({@code 4294967296} is false), and anything else is true. With {@code
   * booleans_oldstyle} {@code #} text is true iff it's an integer other than {@code 0} and {@code
   * -1}.
   */
  public boolean isTruthy(ExecutionContext ctx) {
    return isTruthy(ctx, value);
  }

  /** {@link #isTruthy} on plain text, for callers holding list elements rather than values. */
  public static boolean isTruthy(ExecutionContext ctx, String s) {
    int n = s.length();
    if (n > 0 && s.charAt(0) == '#') {
      boolean oldstyle = ctx.database().config().booleansOldstyle();
      if (CNumbers.isInteger(s, 1, n)) {
        int number = CNumbers.atoi(s, 1, n);
        return oldstyle ? number != 0 && number != -1 : number >= 0;
      }
      if (oldstyle) {
        return false;
      }
      // "#-1 <message>", the usual failure result, is false
      return !(n >= 4 && s.charAt(1) == '-' && s.charAt(2) == '1' && s.charAt(3) == ' ');
    }
    int from = 0;
    int to = n;
    while (from < to && s.charAt(from) == ' ') {
      from++;
    }
    while (to > from && s.charAt(to - 1) == ' ') {
      to--;
    }
    if (from == to) {
      return false;
    }
    return !CNumbers.isInteger(s, from, to) || CNumbers.atoi(s, from, to) != 0;
  }

  /**
   * Matches {@code functions.c}'s {@code fval()}: format with 6 decimal places, strip trailing
   * fractional zeros (and a then-dangling '.'), and normalize "-0" to "0". Does not replicate
   * {@code fp_check_weird()}'s bit-level denormal handling -- only the directly observable
   * NaN/Infinity and "-0" cases (a denormal formats to {@code "-0.000000"}/{@code "0.000000"} and
   * ends up {@code "0"} either way).
   */
  private static String formatDouble(double value) {
    if (Double.isNaN(value)) {
      return "NaN";
    }
    if (Double.isInfinite(value)) {
      return value < 0 ? "-Inf" : "Inf";
    }
    // Fast path for the common integral case (exact below 2^53, and the zero-stripping below
    // would reduce it to exactly this anyway); also folds -0.0 to "0".
    if (value == Math.rint(value) && Math.abs(value) < 0x1p53) {
      return Long.toString((long) value);
    }

    String formatted = formatFixed(value, 6);
    if (formatted.charAt(formatted.length() - 1) == '0') {
      int end = formatted.length();
      while (end > 0 && formatted.charAt(end - 1) == '0') {
        end--;
      }
      if (end > 0 && formatted.charAt(end - 1) == '.') {
        end--;
      }
      formatted = formatted.substring(0, end);
    }
    if (formatted.equals("-0")) {
      formatted = "0";
    }
    return formatted;
  }

  /**
   * Formats {@code value} like C's {@code printf("%.Nf")} under glibc: the double's <em>exact</em>
   * binary value rounded half-to-even at {@code decimals} places, with a leading {@code '-'} for
   * any negative value (so {@code -0.04} at one place is {@code "-0.0"}, oracle-verified via {@code
   * round()}). Deliberately not {@code String.format}: Java rounds the shortest decimal
   * representation half-up, so it disagrees with C wherever that differs from the binary value --
   * oracle-verified {@code round(2.5,0)} is {@code 2}, {@code round(0.125,2)} is {@code 0.12},
   * {@code round(1.005,2)} is {@code 1.00} (the double is just below 1.005) and {@code
   * fdiv(1,2000000)} is {@code 0}, where Java would give {@code 3}/{@code 0.13}/{@code 1.01}/{@code
   * 0.000001}. Callers handle NaN/infinity themselves (as C's {@code fp_check_weird()} does before
   * it ever reaches {@code printf}).
   *
   * <p>Values below {@code 1e9} take a path without {@link BigDecimal}, with the same result.
   */
  public static String formatFixed(double value, int decimals) {
    double magnitude = Math.abs(value);
    if (magnitude < 1e9 && decimals >= 0 && decimals < POWERS_OF_TEN.length) {
      return formatScaled(value < 0, scaledHalfEven(magnitude, decimals), decimals);
    }
    String digits =
        new BigDecimal(magnitude).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString();
    return value < 0 ? "-" + digits : digits;
  }

  private static final long[] POWERS_OF_TEN = {
    1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000, 1_000_000_000
  };

  /**
   * {@code magnitude * 10^decimals}, its exact value rounded half-to-even. The fraction times the
   * power of ten is {@code product + error} exactly, {@code fma} giving what the multiplication
   * rounded off; the error only matters when the product itself sits on a half.
   */
  private static long scaledHalfEven(double magnitude, int decimals) {
    long power = POWERS_OF_TEN[decimals];
    long whole = (long) magnitude;
    double fraction = magnitude - whole;
    double product = fraction * power;
    long down = (long) product;
    long scaled = whole * power + down;
    double pastHalf = product - down - 0.5;
    if (pastHalf == 0) {
      double error = Math.fma(fraction, (double) power, -product);
      return error > 0 || (error == 0 && (scaled & 1) != 0) ? scaled + 1 : scaled;
    }
    return pastHalf > 0 ? scaled + 1 : scaled;
  }

  /** {@code scaled / 10^decimals} written out, with every decimal place. */
  private static String formatScaled(boolean negative, long scaled, int decimals) {
    byte[] text = new byte[21]; // a sign, a point and up to 19 digits
    int start = text.length;
    long rest = scaled;
    for (int written = 0; written <= decimals || rest != 0; written++) {
      if (written == decimals && decimals > 0) {
        text[--start] = '.';
      }
      text[--start] = (byte) ('0' + rest % 10);
      rest /= 10;
    }
    if (negative) {
      text[--start] = '-';
    }
    return new String(text, start, text.length - start, StandardCharsets.ISO_8859_1);
  }

  @Override
  public final boolean equals(Object other) {
    return other instanceof Value that && value.equals(that.value);
  }

  @Override
  public final int hashCode() {
    return value.hashCode();
  }

  @Override
  public String toString() {
    return value;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return this;
  }

  @Override
  public boolean isConstant() {
    return true;
  }
}
