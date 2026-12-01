package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.DbRef;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Immutable wrapper around mushcode's string-typed values -- matching the C reference, where every
 * function call parses string input and formats string output; there is no persistent typed value
 * between calls. Construction only via the static {@code of*} factories; consumption only via the
 * {@code as*} accessors.
 *
 * <p>Numeric/dbref accessors are parse-on-demand and memoized (safe since {@code Value} is
 * immutable); the matching factory pre-populates both the canonical string and the cached field to
 * skip a redundant round-trip when a function already knows its native result type.
 *
 * <p>Also implements {@link Expression} directly, evaluating to itself: a {@code Value} already
 * *is* a constant expression (a literal), so there's no need for a separate wrapper node -- {@code
 * Value.of("x")} can be used anywhere an {@code Expression} is expected, e.g. as a {@code
 * ConcatExpression}/{@code FunctionExpression} child.
 */
public class Value implements Expression {

  private final String value;

  private Long intCache;
  private Double doubleCache;
  private DbRef dbRefCache;

  /**
   * Shared instances for the empty string and small integers -- the values evaluation produces most
   * (empty arguments, unset registers, counters, booleans). Sharing is safe: a {@code Value} is
   * immutable apart from its parse memos, which are deterministic.
   */
  private static final Value EMPTY = new Value("");

  private static final int SMALL_INT_MIN = -128;
  private static final int SMALL_INT_MAX = 1024;
  private static final Value[] SMALL_INTS = new Value[SMALL_INT_MAX - SMALL_INT_MIN + 1];

  static {
    for (int i = SMALL_INT_MIN; i <= SMALL_INT_MAX; i++) {
      Value cached = new Value(Integer.toString(i));
      cached.intCache = (long) i;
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
    result.intCache = value;
    return result;
  }

  public static Value ofDouble(double value) {
    Value result = new Value(formatDouble(value));
    result.doubleCache = value;
    return result;
  }

  public static Value ofDbRef(DbRef value) {
    Value result = new Value(value.toString());
    result.dbRefCache = value;
    return result;
  }

  private Value(String value) {
    this.value = value;
  }

  public String asString() {
    return value;
  }

  public long asInt() {
    return asInt(MushErrors.MUST_BE_INTEGER);
  }

  public long asInt(String errorMessage) {
    if (intCache == null) {
      try {
        intCache = Long.parseLong(CLocale.strip(value));
      } catch (NumberFormatException e) {
        throw new MushValueException(errorMessage);
      }
    }
    return intCache;
  }

  public double asDouble() {
    return asDouble(MushErrors.MUST_BE_NUMBER);
  }

  public double asDouble(String errorMessage) {
    if (doubleCache == null) {
      try {
        doubleCache = Double.parseDouble(CLocale.strip(value));
      } catch (NumberFormatException e) {
        throw new MushValueException(errorMessage);
      }
    }
    return doubleCache;
  }

  public DbRef asDbRef() {
    return asDbRef(MushErrors.NOT_A_DBREF);
  }

  public DbRef asDbRef(String errorMessage) {
    if (dbRefCache == null) {
      try {
        dbRefCache = DbRef.parse(CLocale.strip(value));
      } catch (IllegalArgumentException e) {
        throw new MushValueException(errorMessage);
      }
    }
    return dbRefCache;
  }

  /**
   * Matches {@code functions.c}'s {@code aton()} (which is {@code atof} when compiled with {@code
   * FLOATING_POINTS}, as production is): parses the longest leading numeric prefix and defaults to
   * {@code 0.0} on anything that doesn't even start looking like a number -- never throws.
   * Deliberately separate from the strict, throwing {@link #asDouble()}: many arithmetic functions
   * (e.g. {@code add()}/{@code sub()}) are this lenient by design, oracle-verified (e.g. {@code
   * add(12abc,3)} -> {@code 15}, {@code add(abc,3)} -> {@code 3}).
   */
  public double aton() {
    // C99 strtod (which aton()/atof() ultimately delegate to) also recognizes NaN, Inf[inity] and
    // hex-float leading forms -- oracle-verified: e.g. eq(NaN,0) -> 0 (a real NaN compares unequal
    // to everything, including itself), add(Infinity,1) -> Inf, add(0x10,1) -> 17 (hex, no exponent
    // required despite the C99 grammar technically mandating one -- glibc's strtod accepts it).
    // A hand-written scanner for strtod's leading forms (whitespace, sign, then NaN, Inf[inity],
    // 0x hex float or decimal); no regex, and no allocation on the common plain-integer path.
    String s = value;
    int n = s.length();
    int i = skipSpaces(s, 0);
    boolean negative = false;
    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    if (CLocale.regionMatchesIgnoreCase(s, i, "nan", 0, 3)) {
      return Double.NaN;
    }
    if (CLocale.regionMatchesIgnoreCase(s, i, "inf", 0, 3)) {
      return negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
    }
    if (i + 1 < n && s.charAt(i) == '0' && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
      double hex = scanHexFloat(s, i + 2);
      if (!Double.isNaN(hex)) {
        return negative ? -hex : hex;
      }
    }
    int numberStart = i;
    long mantissa = 0;
    int digits = 0;
    while (i < n && isDigit(s.charAt(i))) {
      if (digits < 18) {
        mantissa = mantissa * 10 + (s.charAt(i) - '0');
      }
      digits++;
      i++;
    }
    boolean simple = digits > 0 && digits <= 15;
    if (i < n && s.charAt(i) == '.') {
      int fractionStart = ++i;
      while (i < n && isDigit(s.charAt(i))) {
        i++;
      }
      if (digits == 0 && i == fractionStart) {
        return 0.0; // a lone "." is no number
      }
      simple &= i == fractionStart;
    } else if (digits == 0) {
      return 0.0;
    }
    if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
      int j = i + 1;
      if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) {
        j++;
      }
      if (j < n && isDigit(s.charAt(j))) {
        while (j < n && isDigit(s.charAt(j))) {
          j++;
        }
        i = j;
        simple = false;
      }
    }
    if (simple) {
      // Up to 15 digits are exact in a double: no need for the decimal parser.
      return negative ? -(double) mantissa : (double) mantissa;
    }
    double magnitude = Double.parseDouble(s.substring(numberStart, i));
    return negative ? -magnitude : magnitude;
  }

  /**
   * The hex-float body after {@code 0x}: hex digits, an optional {@code .} and fraction digits, an
   * optional binary exponent {@code p[+-]digits}. NaN if there's no digit at all (then strtod reads
   * just the {@code 0}).
   */
  private static double scanHexFloat(String s, int i) {
    int n = s.length();
    double magnitude = 0;
    boolean any = false;
    while (i < n && Character.digit(s.charAt(i), 16) >= 0 && s.charAt(i) < 128) {
      magnitude = magnitude * 16 + Character.digit(s.charAt(i++), 16);
      any = true;
    }
    if (i < n && s.charAt(i) == '.') {
      i++;
      double place = 1.0 / 16;
      while (i < n && Character.digit(s.charAt(i), 16) >= 0 && s.charAt(i) < 128) {
        magnitude += Character.digit(s.charAt(i++), 16) * place;
        place /= 16;
        any = true;
      }
    }
    if (!any) {
      return Double.NaN;
    }
    if (i < n && (s.charAt(i) == 'p' || s.charAt(i) == 'P')) {
      int j = i + 1;
      boolean negativeExponent = false;
      if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) {
        negativeExponent = s.charAt(j) == '-';
        j++;
      }
      if (j < n && isDigit(s.charAt(j))) {
        int exponent = 0;
        while (j < n && isDigit(s.charAt(j))) {
          exponent = Math.min(exponent * 10 + (s.charAt(j++) - '0'), 100_000);
        }
        magnitude *= Math.pow(2, negativeExponent ? -exponent : exponent);
      }
    }
    return magnitude;
  }

  /** C-locale {@code isspace}, as the regex {@code \s} the scanners replaced. */
  private static boolean isSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  private static int skipSpaces(String s, int i) {
    while (i < s.length() && isSpace(s.charAt(i))) {
      i++;
    }
    return i;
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
    String s = value;
    int n = s.length();
    int i = skipSpaces(s, 0);
    boolean negative = false;
    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    long parsed = 0;
    boolean overflow = false;
    while (i < n && isDigit(s.charAt(i))) {
      int digit = s.charAt(i++) - '0';
      // Accumulate negatively, so Long.MIN_VALUE itself is representable.
      if (!overflow) {
        if (parsed < (Long.MIN_VALUE + digit) / 10) {
          overflow = true;
        } else {
          parsed = parsed * 10 - digit;
        }
      }
    }
    if (overflow) {
      return (int) (negative ? Long.MIN_VALUE : Long.MAX_VALUE);
    }
    if (!negative) {
      parsed = parsed == Long.MIN_VALUE ? Long.MAX_VALUE : -parsed;
    }
    return (int) parsed;
  }

  /**
   * Matches {@code functions.c}'s {@code xlate()} -- the "is this MUSH-boolean-true" check used by
   * {@code ifelse()}/{@code nonzero()} (and, in the reference source, the lazy {@code land()}/
   * {@code lor()} short-circuit family, not yet ported here). Deliberately distinct from {@link
   * #atoi} truncation: a non-numeric string is falsy under {@code atoi} (truncates to {@code 0},
   * e.g. {@code not(abc)} -> {@code 1}) but *truthy* under {@code xlate} (oracle-verified, e.g.
   * {@code ifelse(abc,yes,no)} -> {@code yes}, {@code ifelse(0.5,yes,no)} -> {@code yes} since
   * {@code "0.5"} isn't a plain integer). Rule: empty (after trimming) is false; a plain integer is
   * true iff nonzero; anything else non-empty is true -- except a leading {@code #}, which gets
   * dbref-specific handling ({@code #<non-negative int>} is true; a {@code "#-1 ..."} error string
   * is false, matching the common {@code #-1 ...} failure-message convention; other {@code #}-led
   * text is true).
   */
  public boolean isTruthy() {
    String trimmed = CLocale.strip(value);
    if (trimmed.startsWith("#")) {
      String rest = trimmed.substring(1);
      try {
        return Long.parseLong(rest) >= 0;
      } catch (NumberFormatException e) {
        return !rest.startsWith("-1 ");
      }
    }
    if (trimmed.isEmpty()) {
      return false;
    }
    try {
      return Long.parseLong(trimmed) != 0;
    } catch (NumberFormatException e) {
      return true;
    }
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
   */
  public static String formatFixed(double value, int decimals) {
    String digits =
        new BigDecimal(Math.abs(value)).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString();
    return value < 0 ? "-" + digits : digits;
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
