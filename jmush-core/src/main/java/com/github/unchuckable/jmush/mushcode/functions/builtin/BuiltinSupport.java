package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.Lbuf.appendTruncating;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.FunctionAdapter;
import java.util.ArrayList;
import java.util.List;

/**
 * Argument-parsing, list-splitting, and output-building helpers shared across all the builtin
 * provider classes: separator arguments ({@code delim_check}), C's token primitives ({@code
 * trim_space_sep}, {@code split_token}, {@code next_token}, {@code list2arr}), range checks ({@code
 * fn_range_check}), padding, and the LBUF-limited appends ({@code safe_str}, {@code safe_chr},
 * {@code print_sep}, ...). Not itself a provider -- it declares no {@code @MushFunction} methods
 * and isn't registered. C's number predicates are {@code model.CNumbers}, its ctype {@code
 * model.CLocale}.
 */
final class BuiltinSupport {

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
   * Port of {@code functions.c}'s {@code fn_range_check}, for a body that has to do something
   * before its range check -- typically answering zero arguments first ({@code trim()} and {@code
   * words()} return {@code ""}/{@code 0}, so {@code words(a,b,c)} reads {@code 1 OR 2}, not the
   * {@code BETWEEN 0 AND 2} a {@code minArgs = 0} annotation would give; oracle-verified). The
   * message is the registry's own ({@link FunctionAdapter#arityError}).
   */
  static void checkArgRange(String name, List<Value> args, int min, int max) {
    if (args.size() < min || args.size() > max) {
      throw new MushValueException(FunctionAdapter.arityError(name, min, max));
    }
  }

  /**
   * C's {@code list2arr}: {@link #trimSpaceSep}, then {@link #splitTokens} -- at least one element
   * (an empty list is one empty element, as C's loops see it).
   */
  static List<String> list2arr(String list, char sep) {
    return splitTokens(trimSpaceSep(list, sep), sep);
  }

  /** {@link #list2arr(String, char)} reading at most {@code max} elements, as C's array bound. */
  static List<String> list2arr(String list, char sep, int max) {
    List<String> tokens = list2arr(list, sep);
    return tokens.size() > max ? tokens.subList(0, max) : tokens;
  }

  /**
   * The list's elements, the rule oracle-verified across {@code iter()}, {@code words()}, {@code
   * first()}, {@code match()} and {@code revwords()}: {@link #list2arr}, except that an empty list
   * has none. So the space separator trims and collapses runs, any other one splits literally.
   */
  static List<String> splitList(String list, char sep) {
    String trimmed = trimSpaceSep(list, sep);
    return trimmed.isEmpty() ? List.of() : splitTokens(trimmed, sep);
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
    return new Token(pos, idx, skipSeparatorRun(s, idx + 1, sep));
  }

  /**
   * C's {@code next_token}: where the token after the one at {@code pos} starts (past the next
   * {@code sep}, and for the space separator past the whole run), or {@code -1} if there is none.
   * {@link #splitToken}'s {@code next} without building a {@link Token}.
   */
  static int nextToken(String s, int pos, char sep) {
    int idx = s.indexOf(sep, pos);
    return idx < 0 ? -1 : skipSeparatorRun(s, idx + 1, sep);
  }

  /**
   * The end of the token at {@code pos}. With {@link #tokenAfter}, walks the same tokens as {@link
   * #splitTokens} without building anything, for functions that only look at the elements.
   */
  static int tokenEnd(String s, int pos, char sep) {
    int end = s.indexOf(sep, pos);
    return end < 0 ? s.length() : end;
  }

  /** Where the token after the one ending at {@code end} starts, or {@code -1} if none does. */
  static int tokenAfter(String s, int end, char sep) {
    return end == s.length() ? -1 : skipSeparatorRun(s, end + 1, sep);
  }

  /** From {@code i}, past any further spaces when {@code sep} is the space separator. */
  private static int skipSeparatorRun(String s, int i, char sep) {
    if (sep == ' ') {
      while (i < s.length() && s.charAt(i) == ' ') {
        i++;
      }
    }
    return i;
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
    while (true) {
      int end = s.indexOf(sep, pos);
      if (end < 0) {
        tokens.add(s.substring(pos));
        return tokens;
      }
      tokens.add(s.substring(pos, end));
      pos = skipSeparatorRun(s, end + 1, sep); // no Token per element: iter() runs through here
    }
  }

  /**
   * {@link #splitTokens} for loops that hand each element on as a {@link Value}: dbrefs come from
   * the shared ones ({@link Value#ofElement}).
   */
  static List<Value> splitValues(String s, char sep) {
    List<Value> values = new ArrayList<>();
    int pos = 0;
    while (true) {
      int end = s.indexOf(sep, pos);
      if (end < 0) {
        values.add(Value.ofElement(s, pos, s.length()));
        return values;
      }
      values.add(Value.ofElement(s, pos, end));
      pos = skipSeparatorRun(s, end + 1, sep);
    }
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
   * Returns {@code s} with {@code lead} copies of {@code fill} before it and {@code trail} copies
   * after it, the whole result silently truncated to {@link Lbuf#MAX_LENGTH} characters -- the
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
    result.repeat(fill, (int) Math.min(lead, Lbuf.MAX_LENGTH));
    appendSafeStr(result, s);
    result.repeat(fill, (int) Math.min(trail, Lbuf.MAX_LENGTH - result.length()));
    return Value.of(result.toString());
  }

  /** C's {@code safe_dbref}: {@code #} and the number, cut wherever the buffer ends. */
  static void appendDbRef(StringBuilder buf, DbRef ref) {
    if (Lbuf.MAX_LENGTH - buf.length() >= 12) {
      ref.appendTo(buf); // "#-2147483648" is 12 characters: always fits
    } else {
      appendTruncating(buf, ref.toString());
    }
  }

  /**
   * Appends an output separator the way C's {@code print_sep} does: character by character with
   * {@code safe_chr}, so it's cut wherever LBUF ends; an empty separator ({@code @@}) adds nothing.
   */
  static void appendSafeSep(StringBuilder buf, String sep) {
    Lbuf.appendTruncating(buf, sep);
  }

  /**
   * Appends {@code item} to the list in {@code out}, after a separator if anything is written yet
   * (C's {@code if (*bufc != bb_p) print_sep(...)}). Returns whether the item fit whole.
   */
  static boolean appendElement(StringBuilder out, String osep, String item) {
    if (out.length() > 0) {
      appendSafeSep(out, osep);
    }
    return appendSafeStr(out, item);
  }

  /** C's {@code arr2list}: {@code items} with separators between them, empty ones too. */
  static Value joinList(List<String> items, String osep) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < items.size(); i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      appendSafeStr(out, items.get(i));
    }
    return Value.of(out.toString());
  }

  /** C {@code safe_chr}: appends {@code c} only while there's room left in LBUF. */
  static void appendSafeChar(StringBuilder buf, char c) {
    if (buf.length() < Lbuf.MAX_LENGTH) {
      buf.append(c);
    }
  }

  /** {@code #-1}: C's {@code NOTHING} as a function result. */
  static final Value NOTHING = Value.ofDbRef(DbRef.NOTHING);
}
