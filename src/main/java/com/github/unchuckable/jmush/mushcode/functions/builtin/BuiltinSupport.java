package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.List;

/**
 * Argument-parsing, list-splitting, and output-building helpers shared across the builtin provider
 * classes ({@link StringFunctions}, {@link ListFunctions}, {@link ControlFunctions}). Not itself a
 * provider -- it declares no {@code @MushFunction} methods and isn't registered.
 */
final class BuiltinSupport {

  // functions.c's LBUF_SIZE (alloc.h) minus the terminating NUL: the longest string any function
  // can produce. mid() rejects a start/len past this (oracle-verified mid(hello,8000,2) errors,
  // mid(hello,7999,2) doesn't), repeat() errors past it, and the padding functions truncate to it
  // (see pad()).
  static final long LBUF_SIZE_MINUS_ONE = 7999;

  private BuiltinSupport() {
    // static helper class, do not instantiate
  }

  /**
   * Shared fill/trim/separator-character validation (C {@code delim_check}): empty means {@code
   * defaultChar}, exactly one char is used as-is, more than one is {@link
   * MushErrors#SEPARATOR_MUST_BE_ONE_CHARACTER} -- not "use the first character". Used directly by
   * {@code iter()} (whose {@code sep}/{@code osep} are lazily evaluated {@code Expression}s), and
   * via {@link #sepArg} by every eager function.
   */
  static char parseFillChar(Value value, char defaultChar) {
    String s = value.asString();
    if (s.isEmpty()) {
      return defaultChar;
    }
    if (s.length() > 1) {
      throw new MushValueException(MushErrors.SEPARATOR_MUST_BE_ONE_CHARACTER);
    }
    return s.charAt(0);
  }

  /**
   * The optional single-character separator/fill argument at {@code index}: space if absent,
   * otherwise validated by {@link #parseFillChar} (also defaulting to space when empty).
   */
  static char sepArg(List<Value> args, int index) {
    return args.size() > index ? parseFillChar(args.get(index), ' ') : ' ';
  }

  /**
   * Shared arity check for functions whose valid shapes are zero args (a sentinel case each caller
   * handles itself), one, or two -- {@code words}/{@code first}/{@code rest}/{@code
   * revwords}/{@code before}/{@code after}. {@link
   * com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry}'s generic {@code
   * minArgs}/{@code maxArgs} check can't express this: anything above two must read {@code "1 OR 2
   * ARGUMENTS"}, not the {@code "BETWEEN 0 AND 2"} a {@code minArgs = 0} annotation would generate
   * (oracle-verified via {@code words(a,b,c)} and {@code before(a,b,c)}). So these methods take the
   * registry's default (unchecked) arity and validate it here instead.
   */
  static void checkOneOrTwoArgs(String name, List<Value> args) {
    if (args.size() > 2) {
      throw new MushValueException("#-1 FUNCTION (" + name + ") EXPECTS 1 OR 2 ARGUMENTS");
    }
  }

  /**
   * Port of {@code functions.c}'s {@code fn_range_check}, for a body that has to do something
   * before its range check (e.g. {@code trim()}'s zero-argument early return). Message wording
   * matches the registry's own check: {@code "N OR M"} for a two-value range, else {@code "BETWEEN
   * N AND M"}.
   */
  static void checkArgRange(String name, List<Value> args, int min, int max) {
    if (args.size() < min || args.size() > max) {
      String expects = max == min + 1 ? min + " OR " + max : "BETWEEN " + min + " AND " + max;
      throw new MushValueException("#-1 FUNCTION (" + name + ") EXPECTS " + expects + " ARGUMENTS");
    }
  }

  /**
   * Full list split, choosing the separator-dependent rule oracle-verified across {@code iter()},
   * {@code words()}, {@code first()}, {@code match()}, and {@code revwords()}: the default space
   * separator collapses runs and trims ({@link #splitCompressed}), any other separator does a
   * plain, non-collapsing split ({@link #splitLiteral}).
   */
  static String[] splitList(String list, char sep) {
    return sep == ' ' ? splitCompressed(list) : splitLiteral(list, sep);
  }

  /**
   * C {@code trim_space_sep}: for the space separator only, strips leading/trailing <em>space
   * characters</em> -- not Java's {@link String#trim()}, which also strips tabs and CR/LF
   * (oracle-verified {@code words(%t a)} is {@code 2} and {@code first(%t a)} is the tab). Any
   * other separator: returned unchanged.
   */
  static String trimSpaceSep(String s, char sep) {
    if (sep != ' ') {
      return s;
    }
    int start = 0;
    int end = s.length();
    while (start < end && s.charAt(start) == ' ') {
      start++;
    }
    while (end > start && s.charAt(end - 1) == ' ') {
      end--;
    }
    return s.substring(start, end);
  }

  /**
   * One C {@code split_token} step over {@code s} from {@code pos}: the token is {@code s[start,
   * end)}, and {@code next} is where the following token starts (past the separator, and for the
   * space separator past the whole run), or {@code -1} if this was the last token.
   */
  record Token(int start, int end, int next) {}

  static Token splitToken(String s, int pos, char sep) {
    int idx = s.indexOf(sep, pos);
    if (idx < 0) {
      return new Token(pos, s.length(), -1);
    }
    int next = idx + 1;
    if (sep == ' ') {
      while (next < s.length() && s.charAt(next) == ' ') {
        next++;
      }
    }
    return new Token(pos, idx, next);
  }

  /**
   * Repeated {@code split_token} over {@code s} as-is (no trimming -- callers that want C's {@code
   * trim_space_sep} first apply {@link #trimSpaceSep}). Unlike {@link #splitList}, always yields at
   * least one token: an empty string is one empty token, which is what C's {@code do}/{@code while}
   * token loops see (oracle-verified {@code member(,)} is {@code 1}).
   */
  static List<String> splitTokens(String s, char sep) {
    List<String> tokens = new ArrayList<>();
    int pos = 0;
    do {
      Token token = splitToken(s, pos, sep);
      tokens.add(s.substring(token.start(), token.end()));
      pos = token.next();
    } while (pos >= 0);
    return tokens;
  }

  /**
   * An output-separator argument (C {@code delim_check} with {@code allow_special}): like {@link
   * #parseFillChar} (empty means a space, more than one character is an error), plus two special
   * values -- {@code @@} ({@code NULL_DELIM_VAR}) means no separator at all, and a CR/LF pair (what
   * {@code %r} evaluates to) means CRLF. Returned as the text to insert between elements.
   * Oracle-verified via {@code elements()} and {@code iter()}.
   */
  static String parseOutputSeparator(Value value) {
    String s = value.asString();
    if (s.equals("@@")) {
      return "";
    }
    if (s.equals("\r\n")) {
      return s;
    }
    return String.valueOf(parseFillChar(value, ' '));
  }

  /**
   * The optional output separator at {@code index} ({@link #parseOutputSeparator}), or {@code
   * defaultSep} if absent -- C's {@code svarargs_preamble} defaults it to the input separator.
   */
  static String osepArg(List<Value> args, int index, String defaultSep) {
    return args.size() > index ? parseOutputSeparator(args.get(index)) : defaultSep;
  }

  /**
   * Splits on runs of {@code ' '}, trimming leading/trailing spaces first (no regex) -- C {@code
   * trim_space_sep}/{@code split_token}/{@code next_token} semantics for the space separator.
   */
  static String[] splitCompressed(String list) {
    String trimmed = trimSpaceSep(list, ' ');
    int n = trimmed.length();
    if (n == 0) {
      return new String[0];
    }
    List<String> parts = new ArrayList<>();
    int i = 0;
    while (i < n) {
      int start = i;
      while (i < n && trimmed.charAt(i) != ' ') {
        i++;
      }
      parts.add(trimmed.substring(start, i));
      while (i < n && trimmed.charAt(i) == ' ') {
        i++;
      }
    }
    return parts.toArray(new String[0]);
  }

  /** Plain, non-collapsing split on a single literal char (no regex). */
  static String[] splitLiteral(String list, char sep) {
    if (list.isEmpty()) {
      return new String[0];
    }
    List<String> parts = new ArrayList<>();
    int start = 0;
    for (int i = 0; i < list.length(); i++) {
      if (list.charAt(i) == sep) {
        parts.add(list.substring(start, i));
        start = i + 1;
      }
    }
    parts.add(list.substring(start));
    return parts.toArray(new String[0]);
  }

  /**
   * Returns {@code s} with {@code lead} copies of {@code fill} before it and {@code trail} copies
   * after it, the whole result silently truncated to {@link #LBUF_SIZE_MINUS_ONE} characters -- the
   * shared body of {@code ljust}/{@code rjust}/{@code center}/{@code space}. Mirrors functions.c,
   * where each piece is clamped to the space left in the LBUF-sized output buffer (oracle-verified:
   * {@code strlen(ljust(x,99999))}, {@code strlen(space(8000))} and {@code
   * strlen(center(hi,20000))} are all {@code 7999}, never an error -- unlike {@code repeat()},
   * which does return {@code #-1 STRING TOO LONG}). Each piece is clamped before it's appended, so
   * an enormous {@code lead}/{@code trail} never allocates more than LBUF.
   *
   * <p>Known gap: C clamps against what's already in the <i>enclosing</i> output buffer (functions
   * write straight into their caller's buffer), so {@code x[space(8000)]} yields 7998 spaces after
   * the {@code x}. Here the clamp is per function result; modeling the enclosing buffer is the
   * DESIGN.md "enforce the LBUF output-truncation limit centrally" item.
   */
  static Value pad(String s, char fill, long lead, long trail) {
    StringBuilder result = new StringBuilder();
    appendRepeated(result, fill, Math.min(lead, LBUF_SIZE_MINUS_ONE));
    appendSafeStr(result, s);
    appendRepeated(result, fill, Math.min(trail, LBUF_SIZE_MINUS_ONE - result.length()));
    return Value.of(result.toString());
  }

  /**
   * Appends {@code s} to {@code buf} with C {@code safe_str}'s exact overflow behavior against an
   * LBUF-sized buffer ({@code stringutil.c}'s {@code safe_copy_str}, max {@link
   * #LBUF_SIZE_MINUS_ONE}): if {@code s} fits, it's appended whole. If it doesn't, the C code first
   * copies up to 7 chars <i>without</i> advancing the buffer pointer, and only commits them if a
   * bulk copy follows -- so the truncated prefix survives only when more than 7 chars of room
   * remain; with 7 or fewer, <i>nothing</i> is written. Oracle-verified via {@code rjust}, which
   * pads first and then {@code safe_str}s its argument: {@code strlen(rjust(abcdefghij,8001))} is
   * {@code 7999} (8 chars of room, {@code abcdefgh} kept), {@code strlen(rjust(abcdefghij,8002))}
   * is {@code 7992} (7 chars of room, string dropped), and {@code rjust(hi,8000)} is 7998 spaces
   * with no {@code h}.
   *
   * @return {@code true} if {@code s} didn't fit whole (C {@code safe_str}'s nonzero return, which
   *     e.g. {@code lnum()} uses to stop generating)
   */
  static boolean appendSafeStr(StringBuilder buf, String s) {
    long room = LBUF_SIZE_MINUS_ONE - buf.length();
    if (s.length() <= room) {
      buf.append(s);
      return false;
    }
    if (room > 7) {
      buf.append(s, 0, (int) room);
    }
    return true;
  }

  /**
   * Appends an output separator the way C's {@code print_sep} does: character by character, each
   * only while there's room left in LBUF ({@code safe_chr}); an empty separator ({@code @@}) adds
   * nothing.
   */
  static void appendSafeSep(StringBuilder buf, String sep) {
    for (int c = 0; c < sep.length() && buf.length() < LBUF_SIZE_MINUS_ONE; c++) {
      buf.append(sep.charAt(c));
    }
  }

  private static void appendRepeated(StringBuilder builder, char c, long count) {
    for (long i = 0; i < count; i++) {
      builder.append(c);
    }
  }

  /** {@code predicates.c}'s {@code is_integer}: optional spaces, sign, digits, spaces. */
  static boolean isInteger(String s) {
    int i = skipSpace(s, 0);
    if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i == s.length()) {
        return false;
      }
    }
    if (i >= s.length() || !isDigit(s.charAt(i))) {
      return false;
    }
    while (i < s.length() && isDigit(s.charAt(i))) {
      i++;
    }
    return skipSpace(s, i) == s.length();
  }

  /**
   * {@code predicates.c}'s {@code is_number}: like {@link #isInteger} plus an optional fraction.
   */
  static boolean isNumber(String s) {
    int i = skipSpace(s, 0);
    if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i == s.length()) {
        return false;
      }
    }
    boolean gotOne = i < s.length() && isDigit(s.charAt(i));
    while (i < s.length() && isDigit(s.charAt(i))) {
      i++;
    }
    if (i < s.length() && s.charAt(i) == '.') {
      i++;
    }
    if (i < s.length() && isDigit(s.charAt(i))) {
      gotOne = true;
    }
    while (i < s.length() && isDigit(s.charAt(i))) {
      i++;
    }
    return gotOne && skipSpace(s, i) == s.length();
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  /** C {@code isspace} in the "C" locale: space, or tab through carriage return (codes 9-13). */
  static boolean isSpace(char c) {
    return CLocale.isSpace(c);
  }

  /** Index of the first non-{@link #isSpace} character at or after {@code i}. */
  static int skipSpace(String s, int i) {
    while (i < s.length() && isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  /** C {@code safe_chr}: appends {@code c} only while there's room left in LBUF. */
  static void appendSafeChar(StringBuilder buf, char c) {
    if (buf.length() < LBUF_SIZE_MINUS_ONE) {
      buf.append(c);
    }
  }
}
