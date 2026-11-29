package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.DbRef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

  // Leading-numeric-prefix patterns for aton() (C atof/strtod) and atoi().
  private static final Pattern ATON_PREFIX =
      Pattern.compile("^\\s*[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

  // C99 strtod (which aton()/atof() ultimately delegate to) also recognizes these three leading
  // forms, none of which the plain decimal ATON_PREFIX above matches -- oracle-verified: e.g.
  // eq(NaN,0) -> 0 (a real NaN compares unequal to everything, including itself), add(Infinity,1)
  // -> Inf, add(0x10,1) -> 17 (hex, no exponent required despite the C99 grammar technically
  // mandating one -- glibc's strtod accepts it).
  private static final Pattern NAN_PREFIX = Pattern.compile("(?i)^\\s*[+-]?nan(\\([^)]*\\))?");
  private static final Pattern INFINITY_PREFIX = Pattern.compile("(?i)^\\s*([+-]?)(infinity|inf)");
  private static final Pattern HEX_FLOAT_PREFIX =
      Pattern.compile("(?i)^\\s*([+-]?)0x([0-9a-f]*)\\.?([0-9a-f]*)(?:p([+-]?\\d+))?");

  private static final Pattern ATOI_PREFIX = Pattern.compile("^\\s*[+-]?\\d+");

  private final String value;

  private Long intCache;
  private Double doubleCache;
  private DbRef dbRefCache;

  public static Value of(String value) {
    return new Value(value);
  }

  public static Value ofInt(long value) {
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
        intCache = Long.parseLong(value.trim());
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
        doubleCache = Double.parseDouble(value.trim());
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
        dbRefCache = DbRef.parse(value.trim());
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
    if (NAN_PREFIX.matcher(value).find()) {
      return Double.NaN;
    }
    Matcher infinityMatcher = INFINITY_PREFIX.matcher(value);
    if (infinityMatcher.find()) {
      return "-".equals(infinityMatcher.group(1))
          ? Double.NEGATIVE_INFINITY
          : Double.POSITIVE_INFINITY;
    }
    Matcher hexMatcher = HEX_FLOAT_PREFIX.matcher(value);
    if (hexMatcher.find() && (!hexMatcher.group(2).isEmpty() || !hexMatcher.group(3).isEmpty())) {
      double magnitude = hexDigitsToDouble(hexMatcher.group(2), hexMatcher.group(3));
      if (hexMatcher.group(4) != null) {
        magnitude *= Math.pow(2, Integer.parseInt(hexMatcher.group(4)));
      }
      return "-".equals(hexMatcher.group(1)) ? -magnitude : magnitude;
    }
    Matcher matcher = ATON_PREFIX.matcher(value);
    if (!matcher.find()) {
      return 0.0;
    }
    try {
      return Double.parseDouble(matcher.group().trim());
    } catch (NumberFormatException e) {
      return 0.0;
    }
  }

  private static double hexDigitsToDouble(String intDigits, String fracDigits) {
    double magnitude = 0;
    for (int i = 0; i < intDigits.length(); i++) {
      magnitude = magnitude * 16 + Character.digit(intDigits.charAt(i), 16);
    }
    double fracValue = 0;
    double place = 1.0 / 16;
    for (int i = 0; i < fracDigits.length(); i++) {
      fracValue += Character.digit(fracDigits.charAt(i), 16) * place;
      place /= 16;
    }
    return magnitude + fracValue;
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
    Matcher matcher = ATOI_PREFIX.matcher(value);
    if (!matcher.find()) {
      return 0;
    }
    String digits = matcher.group().trim();
    long parsed;
    try {
      parsed = Long.parseLong(digits);
    } catch (NumberFormatException e) {
      parsed = digits.startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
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
    String trimmed = value.trim();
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
