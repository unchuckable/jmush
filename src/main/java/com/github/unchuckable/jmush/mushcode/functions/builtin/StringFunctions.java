package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.Lbuf.appendTruncating;
import static com.github.unchuckable.jmush.mushcode.functions.MushFunction.ArityMessage.TOO_FEW_ARGUMENTS;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.pad;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.CNumbers;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.nio.CharBuffer;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Character-level string functions: length, case, substrings, trimming/padding, the
 * substring-separator {@code before}/{@code after} pair, comparison and search ({@code comp},
 * {@code streq}, {@code pos}, {@code lpos}, {@code alphamax}/{@code alphamin}, {@code strmatch}),
 * editing ({@code delete}, {@code edit}, {@code cat}, {@code strcat}, {@code strtrunc}, {@code
 * chomp}, {@code merge}, {@code translate}), escaping ({@code escape}, {@code secure}, {@code
 * reverse}, {@code html_escape}, {@code url_escape}/{@code url_unescape}) and the {@code
 * isnum}/{@code isword}/{@code art} predicates, and {@code columns}. Element-oriented list
 * functions live in {@link ListFunctions}; argument/separator/splitting helpers shared by both live
 * in {@link BuiltinSupport}. Output that can outgrow its input stops at LBUF the way C's writer for
 * each piece cuts.
 */
public final class StringFunctions {

  /** The characters {@link #urlEscape} writes as {@code %xx}. */
  private static final String URL_ESCAPED_CHARS = "<>#%{}|\\^~[]';/?:@=&\"+";

  /**
   * C's {@code sprintf("%%%2x")} of each {@link #URL_ESCAPED_CHARS} character, made once: {@code
   * url_escape} appends these per character, so it shouldn't format (or allocate) each time.
   */
  private static final String[] URL_ESCAPES = new String[128];

  static {
    for (char c : URL_ESCAPED_CHARS.toCharArray()) {
      URL_ESCAPES[c] = String.format(Locale.ROOT, "%%%2x", (int) c);
    }
  }

  private StringFunctions() {
    // static provider class, do not instantiate
  }

  /** {@code comp(a, b)}: C {@code strcmp} sign -- {@code 1}, {@code -1} or {@code 0}. */
  @MushFunction(name = "comp")
  public static Value comp(ExecutionContext ctx, Value a, Value b) {
    int x = a.asString().compareTo(b.asString());
    return Value.ofInt(Integer.signum(x));
  }

  /**
   * {@code streq(a, b)}: {@code 1} if equal under {@code stringutil.c}'s {@code string_compare}
   * with {@code space_compress} on (the default): ASCII case-insensitive, leading whitespace
   * ignored, and any run of whitespace in one matching any run in the other.
   */
  @MushFunction(name = "streq")
  public static Value streq(ExecutionContext ctx, Value a, Value b) {
    return Value.ofInt(
        NameMatching.stringCompare(ctx.database().text(), a.asString(), b.asString()) ? 1 : 0);
  }

  /**
   * {@code pos(needle, haystack)}: 1-based position of the first occurrence, or {@code #-1} (C's
   * {@code safe_nothing}). An empty needle is found at 1 in any non-empty haystack. Only the
   * haystack loses its color codes ({@link Ansi#strip}), so the position counts visible characters
   * and a needle with codes in it is never found.
   */
  @MushFunction(name = "pos")
  public static Value pos(ExecutionContext ctx, Value needle, Value haystack) {
    String h = Ansi.strip(haystack.asString());
    if (h.isEmpty()) {
      return Value.of("#-1");
    }
    int idx = h.indexOf(needle.asString());
    return idx < 0 ? Value.of("#-1") : Value.ofInt(idx + 1);
  }

  /**
   * {@code lpos(str, char)}: the space-separated 0-based positions of {@code char} (only its first
   * character counts; empty means a space) in {@code str}, counting visible characters ({@code str}
   * without its color codes, see {@link Ansi#strip}).
   */
  @MushFunction(name = "lpos")
  public static Value lpos(ExecutionContext ctx, Value str, Value chr) {
    String s = Ansi.strip(str.asString());
    String c = chr.asString();
    char target = c.isEmpty() ? ' ' : c.charAt(0);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) == target) {
        if (out.length() > 0) {
          appendSafeChar(out, ' ');
        }
        appendSafeStr(out, Integer.toString(i));
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code alphamax(a, ...)}/{@code alphamin(a, ...)}: the {@code strcmp}-greatest/least argument.
   * Zero arguments is {@code #-1 TOO FEW ARGUMENTS}.
   */
  @MushFunction(name = "alphamax", minArgs = 1, arityMessage = TOO_FEW_ARGUMENTS)
  public static Value alphamax(ExecutionContext ctx, List<Value> args) {
    String max = args.get(0).asString();
    for (int i = 1; i < args.size(); i++) {
      String s = args.get(i).asString();
      max = max.compareTo(s) > 0 ? max : s;
    }
    return Value.of(max);
  }

  /** See {@link #alphamax}. */
  @MushFunction(name = "alphamin", minArgs = 1, arityMessage = TOO_FEW_ARGUMENTS)
  public static Value alphamin(ExecutionContext ctx, List<Value> args) {
    String min = args.get(0).asString();
    for (int i = 1; i < args.size(); i++) {
      String s = args.get(i).asString();
      min = min.compareTo(s) < 0 ? min : s;
    }
    return Value.of(min);
  }

  /**
   * {@code delete(str, start, count)}: removes {@code count} characters from 0-based {@code start}.
   * {@code start} past the end or {@code count <= 0} returns {@code str} unchanged; a negative
   * {@code start} just shortens the deleted range from the front, as in C. The range's end is C's
   * {@code int} sum, so a huge {@code count} wraps it negative and nothing is deleted
   * (oracle-verified {@code delete(abcdef,1,2147483647)} is {@code abcdef}). Color codes don't
   * count and are all kept, even inside the deleted range, but codes after the last visible
   * character are dropped, and a reset follows unless the last code kept was one ({@link
   * Ansi#copyVisible}).
   */
  @MushFunction(name = "delete")
  public static Value delete(ExecutionContext ctx, Value str, Value startArg, Value countArg) {
    String s = str.asString();
    int start = startArg.atoi();
    int count = countArg.atoi();
    boolean coded = s.indexOf(Ansi.ESC) >= 0;
    int len = coded ? Ansi.visibleLength(s) : s.length();
    if (start >= len || count <= 0) {
      return str;
    }
    int end = start + count; // C's int arithmetic: may wrap
    if (coded) {
      return Value.of(Ansi.copyVisible(s, len, start, end, false));
    }
    int cutStart = Math.max(0, start);
    int cutEnd = Math.min(len, Math.max(cutStart, end));
    return Value.of(s.substring(0, cutStart) + s.substring(cutEnd));
  }

  /**
   * {@code edit(str, from, to)}: replaces every non-overlapping occurrence of {@code from}, left to
   * right. {@code from} of exactly {@code ^}/{@code $} prepends/appends {@code to}; a literal
   * {@code ^}/{@code $} is written {@code \^}/{@code %^} (etc.) <em>after</em> evaluation. An empty
   * {@code from} changes nothing. Output is capped at LBUF the way C's {@code safe_chr}/{@code
   * safe_str} do. Color codes: see {@link #editCoded}.
   */
  @MushFunction(name = "edit")
  public static Value edit(ExecutionContext ctx, Value str, Value fromArg, Value toArg) {
    String src = str.asString();
    String from = fromArg.asString();
    String to = toArg.asString();
    if (src.indexOf(Ansi.ESC) >= 0 || from.indexOf(Ansi.ESC) >= 0 || to.indexOf(Ansi.ESC) >= 0) {
      return Value.of(editCoded(src, from, to));
    }
    StringBuilder out = new StringBuilder();
    if (from.equals("^")) {
      appendSafeStr(out, to);
      appendSafeStr(out, src);
      return Value.of(out.toString());
    }
    if (from.equals("$")) {
      appendSafeStr(out, src);
      appendSafeStr(out, to);
      return Value.of(out.toString());
    }
    if (from.length() == 2
        && (from.charAt(0) == '\\' || from.charAt(0) == '%')
        && (from.charAt(1) == '$' || from.charAt(1) == '^')) {
      from = from.substring(1);
    }
    if (from.isEmpty()) {
      appendSafeStr(out, src);
      return Value.of(out.toString());
    }
    int i = 0;
    for (int match = src.indexOf(from); match >= 0; match = src.indexOf(from, i)) {
      appendTruncating(out, src, i, match); // C copies the unmatched text with safe_chr
      appendSafeStr(out, to);
      i = match + from.length();
    }
    appendTruncating(out, src, i, src.length());
    return Value.of(out.toString());
  }

  /**
   * {@code set.c}'s {@code edit_string} (and {@code replace_string_ansi}) when any of the strings
   * has an escape character. A reset ending {@code from} or {@code to} is cut off first (so a code
   * can be swapped for another). For {@code ^}/{@code $}, if {@code to} has a code, both parts are
   * copied code by code ({@link Ansi#codeEnd}), and a reset follows unless the last code was one.
   * Otherwise {@code src} is scanned for {@code from} with every code in it copied whole -- a match
   * can't start inside a code, unless {@code from} starts with an {@code ESC} -- and a reset
   * follows unless the last code copied (from {@code src} or {@code to}) was one; an empty {@code
   * from} only does that.
   */
  private static String editCoded(String src, String from, String to) {
    if (from.endsWith(Ansi.NORMAL)) {
      from = from.substring(0, from.length() - Ansi.NORMAL.length());
    }
    if (to.endsWith(Ansi.NORMAL)) {
      to = to.substring(0, to.length() - Ansi.NORMAL.length());
    }
    StringBuilder out = new StringBuilder();
    boolean prepend = from.equals("^");
    if (prepend || from.equals("$")) {
      String first = prepend ? to : src;
      String second = prepend ? src : to;
      if (to.indexOf(Ansi.ESC) < 0) {
        appendSafeStr(out, first);
        appendSafeStr(out, second);
      } else {
        boolean haveNormal = copyCoded(out, first, true);
        haveNormal = copyCoded(out, second, haveNormal);
        if (!haveNormal) {
          appendSafeStr(out, Ansi.NORMAL);
        }
      }
      return out.toString();
    }
    if (from.length() == 2
        && (from.charAt(0) == '\\' || from.charAt(0) == '%')
        && (from.charAt(1) == '$' || from.charAt(1) == '^')) {
      from = from.substring(1);
    }
    boolean codedTo = to.indexOf(Ansi.ESC) >= 0;
    char first = from.isEmpty() ? 0 : from.charAt(0);
    boolean haveNormal = true;
    int i = 0;
    int n = src.length();
    while (i < n) {
      while (i < n && src.charAt(i) != first) {
        if (src.charAt(i) == Ansi.ESC) {
          int end = Ansi.codeEnd(src, i);
          appendTruncating(out, src, i, end);
          haveNormal = Ansi.isNormalAt(src, i);
          i = end;
        } else {
          appendSafeChar(out, src.charAt(i++));
        }
      }
      if (i >= n) {
        break;
      }
      if (src.startsWith(from, i)) {
        if (codedTo) {
          haveNormal = copyCoded(out, to, haveNormal);
        } else {
          appendSafeStr(out, to);
        }
        i += from.length();
      } else if (first == Ansi.ESC) {
        int end = Ansi.codeEnd(src, i);
        appendTruncating(out, src, i, end);
        haveNormal = Ansi.isNormalAt(src, i);
        i = end;
      } else {
        appendSafeChar(out, src.charAt(i++));
      }
    }
    if (!haveNormal) {
      appendTruncating(out, Ansi.NORMAL);
    }
    return out.toString();
  }

  /**
   * {@code set.c}'s {@code COPY_ANSI_STR}: {@code s} character by character, each code whole;
   * returns whether the last code was a reset ({@code haveNormal} if there was none).
   */
  private static boolean copyCoded(StringBuilder out, String s, boolean haveNormal) {
    int i = 0;
    while (i < s.length()) {
      if (s.charAt(i) == Ansi.ESC) {
        int end = Ansi.codeEnd(s, i);
        appendTruncating(out, s, i, end);
        haveNormal = Ansi.isNormalAt(s, i);
        i = end;
      } else {
        appendSafeChar(out, s.charAt(i++));
      }
    }
    return haveNormal;
  }

  /** {@code strcat(a, ...)}: concatenates its arguments with no separator. */
  @MushFunction(name = "strcat")
  public static Value strcat(ExecutionContext ctx, List<Value> args) {
    StringBuilder out = new StringBuilder();
    for (Value arg : args) {
      appendSafeStr(out, arg.asString());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code strtrunc(str, n)}: the first {@code n} characters ({@code atoi}). A negative {@code n}
   * gives the whole string: C compares it against {@code strlen()} as unsigned, so it counts as
   * "longer than the string" and its {@code #-1 OUT OF RANGE} branch is unreachable
   * (oracle-verified {@code strtrunc(abcdef,-1)} is {@code abcdef}). Color codes don't count; those
   * before the cut are kept and a reset follows if there were any ({@link Ansi#truncate}, which
   * reads a code by {@code strip_ansi}'s rule, unlike {@link #left}).
   */
  @MushFunction(name = "strtrunc")
  public static Value strtrunc(ExecutionContext ctx, Value str, Value n) {
    String s = str.asString();
    int number = n.atoi();
    if (s.indexOf(Ansi.ESC) >= 0) {
      int len = Ansi.visibleLength(s);
      return Value.of(Ansi.truncate(s, number < 0 || number > len ? len : number));
    }
    if (number < 0 || number > s.length()) {
      number = s.length();
    }
    return Value.of(s.substring(0, number));
  }

  /** {@code chomp(str)}: removes one trailing CR/LF pair (what {@code %r} produces), if present. */
  @MushFunction(name = "chomp")
  public static Value chomp(ExecutionContext ctx, Value str) {
    String s = str.asString();
    return s.endsWith("\r\n") ? Value.of(s.substring(0, s.length() - 2)) : str;
  }

  /**
   * {@code translate()}'s {@code %}-escape of one special character, as the constant string C's
   * {@code safe_str} appends (so a piece that doesn't fit is dropped whole, as in C).
   */
  private static String percentEscape(char c) {
    return switch (c) {
      case '\\' -> "%\\";
      case '%' -> "%%";
      case '[' -> "%[";
      case ']' -> "%]";
      case '{' -> "%{";
      case '}' -> "%}";
      case '(' -> "%(";
      case ')' -> "%)";
      default -> null;
    };
  }

  /**
   * {@code merge(s1, s2, c)}: {@code s1} with each occurrence of the character {@code c} (empty: a
   * space) replaced by the character at the same position in {@code s2}. The strings must be the
   * same length ({@code #-1 STRING LENGTHS MUST BE EQUAL}) and {@code c} at most one character
   * ({@code #-1 TOO MANY CHARACTERS}).
   */
  @MushFunction(name = "merge")
  public static Value merge(ExecutionContext ctx, Value first, Value second, Value character) {
    String s1 = first.asString();
    String s2 = second.asString();
    String c = character.asString();
    if (s1.length() != s2.length()) {
      return Value.of("#-1 STRING LENGTHS MUST BE EQUAL");
    }
    if (c.length() > 1) {
      return Value.of("#-1 TOO MANY CHARACTERS");
    }
    char target = c.isEmpty() ? ' ' : c.charAt(0);
    int n = Math.min(s1.length(), Lbuf.MAX_LENGTH);
    StringBuilder out = new StringBuilder(n);
    for (int i = 0; i < n; i++) {
      out.append(s1.charAt(i) == target ? s2.charAt(i) : s1.charAt(i));
    }
    return Value.of(out.toString());
  }

  /** {@code art(word)}: {@code an} if {@code word} starts with an (ASCII) vowel, else {@code a}. */
  @MushFunction(name = "art")
  public static Value art(ExecutionContext ctx, Value word) {
    String s = word.asString();
    char c = s.isEmpty() ? 0 : CLocale.toLower(s.charAt(0));
    return Value.of(c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' ? "an" : "a");
  }

  /**
   * {@code translate(str, type)}: type {@code s} (or {@code 0}) turns newlines into spaces and
   * drops carriage returns; {@code p} (or any other non-zero {@code atoi}) rewrites characters into
   * the {@code %}-substitutions that reproduce them ({@code %r}, {@code %b} for a space followed by
   * another space, {@code %%}, {@code %[}, ...). Either argument empty gives {@code ""}. Color
   * codes: see {@link #translateCoded}.
   */
  @MushFunction(name = "translate")
  public static Value translate(ExecutionContext ctx, Value str, Value typeArg) {
    String s = str.asString();
    String t = typeArg.asString();
    if (s.isEmpty() || t.isEmpty()) {
      return Value.of("");
    }
    boolean percent = t.charAt(0) == 's' ? false : t.charAt(0) == 'p' || typeArg.atoi() != 0;
    if (s.indexOf(Ansi.ESC) >= 0) {
      return Value.of(translateCoded(s, percent));
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      translateChar(out, s.charAt(i), i + 1 < s.length() ? s.charAt(i + 1) : 0, percent);
    }
    return Value.of(out.toString());
  }

  /** {@code translate()} of one character other than {@code ESC}; {@code next} is 0 at the end. */
  private static void translateChar(StringBuilder out, char c, char next, boolean percent) {
    switch (c) {
      case ' ':
        if (percent && next == ' ') {
          appendSafeStr(out, "%b");
        } else {
          appendSafeChar(out, ' ');
        }
        break;
      case '\r':
        break;
      case '\n':
        if (percent) {
          appendSafeStr(out, "%r");
        } else {
          appendSafeChar(out, ' ');
        }
        break;
      default:
        String escaped = percent ? percentEscape(c) : null;
        if (escaped != null) {
          appendSafeStr(out, escaped);
        } else {
          appendSafeChar(out, c);
        }
    }
  }

  /**
   * {@code stringutil.c}'s {@code translate_string}'s {@code %x} numbers ({@code ansi_numtab}), by
   * SGR number; {@code null} where C has none.
   */
  private static final String[] ANSI_NUMTAB = new String[48];

  static {
    String[][] numbers = {
      {"0", "%xn"},
      {"1", "%xh"},
      {"4", "%xu"},
      {"5", "%xf"},
      {"7", "%xi"},
      {"30", "%xx"},
      {"31", "%xr"},
      {"32", "%xg"},
      {"33", "%xy"},
      {"34", "%xb"},
      {"35", "%xm"},
      {"36", "%xc"},
      {"37", "%xw"},
      {"40", "%xX"},
      {"41", "%xR"},
      {"42", "%xG"},
      {"43", "%xY"},
      {"44", "%xB"},
      {"45", "%xM"},
      {"46", "%xC"},
      {"47", "%xW"}
    };
    for (String[] number : numbers) {
      ANSI_NUMTAB[Integer.parseInt(number[0])] = number[1];
    }
  }

  /**
   * {@code translate_string} on text with an escape character, ported literally: C works on a
   * NUL-terminated copy it writes into. An {@code ESC} takes everything up to the next {@code m}
   * anywhere after it (no {@code m}: the {@code ESC} is copied): type {@code s} drops it, type
   * {@code p} reads the characters from two after the {@code ESC} as {@code ;}-separated numbers
   * ({@code atoi}) and writes each one's {@code %x} substitution ({@link #ANSI_NUMTAB}; others are
   * dropped, an empty list reads as {@code 0}). C ends each number by writing a NUL over its {@code
   * ;}, and with the {@code m} right after the {@code ESC} that read starts past the {@code m}, so
   * such a NUL can end the whole translation early -- the copy reproduces that too.
   */
  private static String translateCoded(String s, boolean percent) {
    char[] old = new char[s.length() + 1];
    s.getChars(0, s.length(), old, 0);
    CharBuffer chars = CharBuffer.wrap(old);
    StringBuilder out = new StringBuilder();
    for (int j = 0; old[j] != 0; j++) {
      if (old[j] != Ansi.ESC) {
        translateChar(out, old[j], old[j + 1], percent);
        continue;
      }
      int c = indexOf(old, j, 'm');
      if (c < 0) {
        appendSafeChar(out, Ansi.ESC);
        continue;
      }
      if (!percent) {
        j = c;
        continue;
      }
      old[c] = 0;
      int k = j + 2;
      int p;
      do {
        p = indexOf(old, k, ';');
        if (p >= 0) {
          old[p++] = 0;
        }
        int number = CNumbers.atoi(chars, k, indexOf(old, k, (char) 0));
        if (number >= 0 && number < ANSI_NUMTAB.length && ANSI_NUMTAB[number] != null) {
          appendTruncating(out, ANSI_NUMTAB[number]);
        }
        k = p;
      } while (p >= 0 && old[p] != 0);
      j = c;
    }
    return out.toString();
  }

  /**
   * C's {@code index()} on a NUL-terminated array: the first {@code c} from {@code from}, or -1.
   */
  private static int indexOf(char[] s, int from, char c) {
    for (int i = from; ; i++) {
      if (s[i] == c) {
        return i;
      }
      if (s[i] == 0) {
        return -1;
      }
    }
  }

  /**
   * {@code escape(str)}: backslash-escapes {@code % \ [ ] { } ;} -- and always puts a backslash in
   * front of the very first character, special or not (C's {@code switch} falls through into a
   * "nothing written yet" check), so the result can't start evaluating. Not comma-split.
   */
  @MushFunction(name = "escape", catenateArgs = true)
  public static Value escape(ExecutionContext ctx, Value str) {
    String s = str.asString();
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if ("%\\[]{};".indexOf(c) >= 0) {
        appendSafeChar(out, '\\');
      }
      if (out.length() == 0) {
        appendSafeChar(out, '\\');
      }
      appendSafeChar(out, c);
    }
    return Value.of(out.toString());
  }

  /**
   * {@code secure(str)}: replaces each of {@code % $ \ [ ] ( ) { } , ;} with a space. Not
   * comma-split, so commas in the argument are kept as text (and then replaced).
   */
  @MushFunction(name = "secure", catenateArgs = true)
  public static Value secure(ExecutionContext ctx, Value str) {
    String s = str.asString();
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      out.append("%$\\[](){},;".indexOf(c) >= 0 ? ' ' : c);
    }
    return Value.of(out.toString());
  }

  /** {@code reverse(str)}: the characters in reverse order. Not comma-split. */
  @MushFunction(name = "reverse", catenateArgs = true)
  public static Value reverse(ExecutionContext ctx, Value str) {
    return Value.of(new StringBuilder(str.asString()).reverse().toString());
  }

  /** {@code html_escape(str)}: escapes {@code < > & "} as HTML entities. Not comma-split. */
  @MushFunction(name = "html_escape", catenateArgs = true)
  public static Value htmlEscape(ExecutionContext ctx, Value str) {
    String s = str.asString();
    StringBuilder escaped = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '<':
          escaped.append("&lt;");
          break;
        case '>':
          escaped.append("&gt;");
          break;
        case '&':
          escaped.append("&amp;");
          break;
        case '"':
          escaped.append("&quot;");
          break;
        default:
          escaped.append(c);
      }
    }
    StringBuilder out = new StringBuilder();
    appendSafeStr(out, escaped.toString());
    return Value.of(out.toString());
  }

  /**
   * {@code url_escape(str)}: {@code %xx} (lowercase hex, as C's {@code "%%%2x"}) for each of {@code
   * < > # % { } | \ ^ ~ [ ] ' ; / ? : @ = & " +}, {@code +} for a space. Not comma-split. Stops at
   * the first piece that doesn't fit in LBUF.
   */
  @MushFunction(name = "url_escape", catenateArgs = true)
  public static Value urlEscape(ExecutionContext ctx, Value str) {
    String s = str.asString();
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      boolean over;
      if (URL_ESCAPED_CHARS.indexOf(c) >= 0) {
        over = appendSafeStr(out, URL_ESCAPES[c]);
      } else {
        over = out.length() >= Lbuf.MAX_LENGTH;
        appendSafeChar(out, c == ' ' ? '+' : c);
      }
      if (over) {
        break;
      }
    }
    return Value.of(out.toString());
  }

  /**
   * {@code url_unescape(str)}: {@code +} becomes a space and {@code %xx} the character it encodes
   * -- but only printable ASCII ({@code 0x20}-{@code 0x7e}); anything else is dropped. A {@code %}
   * always consumes the two characters after it (fewer at the end of the string). Not comma-split.
   */
  @MushFunction(name = "url_unescape", catenateArgs = true)
  public static Value urlUnescape(ExecutionContext ctx, Value str) {
    String s = str.asString();
    StringBuilder out = new StringBuilder();
    int i = 0;
    while (i < s.length() && out.length() < Lbuf.MAX_LENGTH) {
      char c = s.charAt(i);
      if (c == '+') {
        out.append(' ');
        i++;
      } else if (c == '%') {
        int code = parseHexPair(s, i + 1);
        if (code > 0x1f && code < 0x7f) {
          out.append((char) code);
        }
        i = Math.min(i + 3, s.length());
      } else {
        out.append(c);
        i++;
      }
    }
    return Value.of(out.toString());
  }

  /**
   * C's {@code sscanf(two_chars, "%x")} reduced to what can reach the printable range: both
   * characters must be hex digits (a lone digit, a sign or a {@code 0x} prefix all give a value
   * below {@code 0x20} or a huge unsigned one). Returns -1 if they aren't.
   */
  private static int parseHexPair(String s, int at) {
    if (at + 2 > s.length()) {
      return -1;
    }
    char hi = s.charAt(at);
    char lo = s.charAt(at + 1);
    if (!HexFormat.isHexDigit(hi) || !HexFormat.isHexDigit(lo)) {
      return -1;
    }
    return HexFormat.fromHexDigit(hi) * 16 + HexFormat.fromHexDigit(lo);
  }

  /** {@code isnum(str)}: {@code 1} if {@code predicates.c}'s {@code is_number} accepts it. */
  @MushFunction(name = "isnum")
  public static Value isnum(ExecutionContext ctx, Value str) {
    return Value.ofInt(CNumbers.isNumber(str.asString()) ? 1 : 0);
  }

  /** {@code isword(str)}: {@code 1} if every character is an ASCII letter (so {@code ""} is 1). */
  @MushFunction(name = "isword")
  public static Value isword(ExecutionContext ctx, Value str) {
    String s = str.asString();
    return Value.ofInt(s.chars().allMatch(c -> CLocale.isAlpha((char) c)) ? 1 : 0);
  }

  /**
   * {@code cat(a, ...)}: the arguments joined with single spaces. Written as C's {@code fun_cat}
   * does, each argument with {@code safe_str} and each space with {@code safe_chr}, so it stops at
   * LBUF: an argument that doesn't fit is cut only if more than 7 characters of room remain, else
   * dropped (see {@link Lbuf#appendSafeStr}).
   */
  @MushFunction(name = "cat")
  public static Value cat(ExecutionContext ctx, List<Value> args) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < args.size(); i++) {
      if (i > 0) {
        appendSafeChar(out, ' ');
      }
      appendSafeStr(out, args.get(i).asString());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code strlen(str)}: the visible length, color codes not counted ({@link Ansi#visibleLength},
   * C's {@code strlen(strip_ansi(..))}). {@code catenateArgs = true}: {@code STRLEN} has {@code
   * nargs = -1} in functions.c's table, so its argument is never comma-split (oracle-verified
   * {@code strlen(a,b)} is 3, the length of literal {@code a,b}, not an arg-count error) -- see
   * {@code @MushFunction#catenateArgs}.
   */
  @MushFunction(name = "strlen", catenateArgs = true)
  public static Value strlen(ExecutionContext ctx, Value a) {
    return Value.ofInt(Ansi.visibleLength(a.asString()));
  }

  /**
   * {@code lcstr(str)}. Lowercases the whole string. {@code catenateArgs = true} (see {@link
   * #strlen}'s note and {@code @MushFunction#catenateArgs}): {@code str} is never comma-split, so
   * {@code lcstr(a,add(1,2))} is {@code "a,add(1,2)"} (the literal, unevaluated text -- {@code
   * add(1,2)}'s own {@code (} never gets a function-check chance, since the one-shot check was
   * already burned on the failed {@code "a,add"} name candidate), not {@code "a,3"} -- while {@code
   * lcstr(add(1,2))} (no comma) evaluates normally to {@code "3"}.
   *
   * <p>Case mapping follows the server's {@code TextRules}: in compatible mode ASCII letters only,
   * as C's {@code tolower} in the C locale -- {@code é} and {@code ß} stay as they are. (Typed
   * input never contains them in C, see {@code TextRules.filterInput}; database text can.)
   */
  @MushFunction(name = "lcstr", catenateArgs = true)
  public static Value lcstr(ExecutionContext ctx, Value str) {
    return Value.of(ctx.database().text().toLower(str.asString()));
  }

  /** {@code ucstr(str)} -- like {@link #lcstr}, but uppercases. */
  @MushFunction(name = "ucstr", catenateArgs = true)
  public static Value ucstr(ExecutionContext ctx, Value str) {
    return Value.of(ctx.database().text().toUpper(str.asString()));
  }

  /**
   * {@code capstr(str)} -- like {@link #lcstr}/{@link #ucstr} (same {@code catenateArgs}
   * semantics), but leaves {@code str} otherwise unchanged and uppercases only its first character,
   * by the server's {@code TextRules} (a no-op if that character isn't a cased letter). Empty
   * {@code str} (including zero args, since {@code catenateArgs} parses an empty span to {@code
   * Value.of("")}) returns {@code ""}.
   */
  @MushFunction(name = "capstr", catenateArgs = true)
  public static Value capstr(ExecutionContext ctx, Value str) {
    return Value.of(ctx.database().text().capitalize(str.asString()));
  }

  /**
   * {@code strmatch(str, pattern)}. {@code "1"} if the whole of {@code str} wildcard-matches {@code
   * pattern} (see {@link WildcardMatcher}, the same matcher {@code switch()} and {@code match()}
   * use), else {@code "0"}. Exactly two arguments (functions.c's {@code nargs = 2}).
   */
  @MushFunction(name = "strmatch")
  public static Value strmatch(ExecutionContext ctx, Value str, Value pattern) {
    return Value.of(WildcardMatcher.matches(pattern.asString(), str.asString()) ? "1" : "0");
  }

  /**
   * {@code left(str, n)}. {@code n} is {@code atoi()}-truncated (lenient). Returns "" if the string
   * has no visible characters or {@code n < 1}; otherwise the first {@code n} chars, silently
   * clamped to the string's length if {@code n} overshoots -- never an error either direction.
   *
   * <p>Color codes don't count ({@link Ansi#copyVisible}, the same for {@link #right}, {@link #mid}
   * and {@link #delete}): {@code n} counts visible characters, every code before the last one taken
   * is kept -- even one in front of the cut-off part -- and a reset follows unless the last code
   * kept was one.
   */
  @MushFunction(name = "left")
  public static Value left(ExecutionContext ctx, Value str, Value n) {
    String s = str.asString();
    int count = n.atoi();
    if (s.indexOf(Ansi.ESC) >= 0) {
      if (Ansi.visibleLength(s) < 1 || count < 1) {
        return Value.of("");
      }
      return Value.of(Ansi.copyVisible(s, count, 0, count, true));
    }
    if (s.isEmpty() || count < 1) {
      return Value.of("");
    }
    return Value.of(s.substring(0, Math.min(count, s.length())));
  }

  /** {@code right(str, n)} -- same rules as {@link #left}, but returns the last {@code n} chars. */
  @MushFunction(name = "right")
  public static Value right(ExecutionContext ctx, Value str, Value n) {
    String s = str.asString();
    int count = n.atoi();
    if (s.indexOf(Ansi.ESC) >= 0) {
      int len = Ansi.visibleLength(s);
      if (len < 1 || count < 1) {
        return Value.of("");
      }
      int start = count > len ? 0 : len - count;
      return Value.of(Ansi.copyVisible(s, start + count, start, start + count, true));
    }
    if (s.isEmpty() || count < 1) {
      return Value.of("");
    }
    int start = Math.max(0, s.length() - count);
    return Value.of(s.substring(start));
  }

  /**
   * {@code mid(str, start, len)}. Both args {@code atoi()}-truncated. Unlike {@link #left}/{@link
   * #right}, negative or too-large (see {@link Lbuf#MAX_LENGTH}) input is an error ({@link
   * MushErrors#OUT_OF_RANGE}), not silently clamped -- after {@code atoi()}'s 32-bit wrap, so
   * {@code mid(abcdef,4294967297,2)} is {@code bc}, not an error (oracle-verified). Returns "" (not
   * an error) if {@code start} is past the end of the string or {@code len == 0}; otherwise clamps
   * {@code start + len} down to the string's length. Color codes don't count (see {@link #left}).
   */
  @MushFunction(name = "mid")
  public static Value mid(ExecutionContext ctx, Value str, Value startArg, Value lenArg) {
    long start = startArg.atoi();
    long len = lenArg.atoi();
    if (start < 0 || len < 0 || start > Lbuf.MAX_LENGTH || len > Lbuf.MAX_LENGTH) {
      throw new MushValueException(MushErrors.OUT_OF_RANGE);
    }
    String s = str.asString();
    if (s.indexOf(Ansi.ESC) >= 0) {
      int visible = Ansi.visibleLength(s);
      if (start >= visible || len == 0) {
        return Value.of("");
      }
      int end = (int) Math.min(start + len, visible);
      return Value.of(Ansi.copyVisible(s, end, (int) start, end, true));
    }
    if (start >= s.length() || len == 0) {
      return Value.of("");
    }
    int end = (int) Math.min(start + len, s.length());
    return Value.of(s.substring((int) start, end));
  }

  /**
   * {@code trim(str[, side[, char]])}. Only {@code side}'s first character counts, as C's {@code
   * switch}: {@code l}/{@code r} (case-insensitive) trim only that end, so {@code left} is {@code
   * l}; anything else (including empty or omitted) trims both. {@code char} is a single trim
   * character (see {@link BuiltinSupport#parseFillChar}), defaulting to space. C's right trim never
   * removes the first character ({@code lastchar} starts there), so a string made only of trim
   * characters keeps one when trimming right only: {@code trim(xxx,r,x)} is {@code x}
   * (oracle-verified), while trimming both ends then removes that one too.
   */
  // No annotation arity: C's fun_trim returns "" for zero arguments *before* its own 1-3 range
  // check (oracle-verified trim() and trim(%q9) are empty), which a registry-level check can't
  // express.
  @MushFunction(name = "trim")
  public static Value trim(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("TRIM", args, 1, 3);
    String s = args.get(0).asString();
    String side = args.size() > 1 ? args.get(1).asString() : "";
    char trimChar = sepArg(args, 2);
    char sideLetter = side.isEmpty() ? 0 : CLocale.toLower(side.charAt(0));
    boolean trimLeft = sideLetter != 'r';
    boolean trimRight = sideLetter != 'l';

    int end = s.length();
    if (trimRight) {
      // C's lastchar: the last non-trim character, or the first character if there is none
      end = Math.min(1, s.length());
      for (int i = s.length() - 1; i >= 0; i--) {
        if (s.charAt(i) != trimChar) {
          end = i + 1;
          break;
        }
      }
    }
    int start = 0;
    if (trimLeft) {
      while (start < end && s.charAt(start) == trimChar) {
        start++;
      }
    }
    return Value.of(s.substring(start, end));
  }

  /**
   * {@code ljust(str, width[, fillchar])}. {@code width} is {@code atoi()}-truncated. Pads on the
   * right with {@code fillchar} (see {@link BuiltinSupport#parseFillChar}, defaulting to space); if
   * {@code width} doesn't exceed the string's length (including a negative width), the string is
   * returned unchanged -- this never truncates. Output past Lbuf.SIZE-1 is silently truncated, not
   * an error (see {@link BuiltinSupport#pad}). The length is the visible one: color codes in {@code
   * str} don't count ({@link Ansi#visibleLength}), the same for {@link #rjust} and {@link #center}.
   */
  @MushFunction(name = "ljust", minArgs = 2, maxArgs = 3)
  public static Value ljust(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char fill = sepArg(args, 2);
    long spaces = width - Ansi.visibleLength(s);
    if (spaces <= 0) {
      return Value.of(s);
    }
    return pad(s, fill, 0, spaces);
  }

  /**
   * {@code rjust(str, width[, fillchar])} -- like {@link #ljust}, but pads on the left, including
   * the same LBUF truncation.
   */
  @MushFunction(name = "rjust", minArgs = 2, maxArgs = 3)
  public static Value rjust(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char fill = sepArg(args, 2);
    long spaces = width - Ansi.visibleLength(s);
    if (spaces <= 0) {
      return Value.of(s);
    }
    return pad(s, fill, spaces, 0);
  }

  /**
   * {@code before(str[, sep])} / {@code after(str[, sep])}. {@code sep} is an arbitrary-length
   * literal substring (not a single char, not a wildcard), defaulting to {@code " "} if omitted or
   * empty. Zero args returns {@code ""} (oracle-verified, same {@code nfargs == 0} pattern as
   * {@link ListFunctions#words}/{@link ListFunctions#first}/{@link ListFunctions#rest}), before the
   * 1-2 range check ({@link BuiltinSupport#checkArgRange}). <b>Only</b> if {@code sep} ends up
   * exactly a single space does {@code str} get leading/trailing-trimmed first ({@link
   * BuiltinSupport#trimSpaceSep}: spaces only, not tabs or newlines) -- oracle-verified {@code
   * before(hello world,wor)} is {@code "hello "} (untrimmed, {@code sep} isn't a space) vs {@code
   * before( a b c )} is {@code "a"} (trimmed first, default {@code sep} is a space). The search
   * itself is a plain literal substring find -- {@code String.indexOf(String)} is exactly
   * equivalent to functions.c's char-by-char {@code index()} + {@code strncmp} scan, no need to
   * hand-roll it. {@code before()} returns everything up to (not including) the match, or the whole
   * (possibly-trimmed) string if there's no match; {@code after()} returns everything after the
   * match, or {@code ""} if there's no match.
   */
  @MushFunction(name = "before")
  public static Value before(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("BEFORE", args, 1, 2);
    Split split = split(args);
    return Value.of(split.at() < 0 ? split.text() : split.text().substring(0, split.at()));
  }

  /** See {@link #before} -- same rules, but returns everything after the match. */
  @MushFunction(name = "after")
  public static Value after(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("AFTER", args, 1, 2);
    Split split = split(args);
    return Value.of(
        split.at() < 0 ? "" : split.text().substring(split.at() + split.separator().length()));
  }

  /** {@code before}/{@code after}'s search: the text, its separator and where it occurs. */
  private record Split(String text, String separator, int at) {}

  /**
   * The separator defaults to (and an empty one is) a space; with a space separator, the text's
   * leading and trailing spaces go first.
   */
  private static Split split(List<Value> args) {
    String text = args.get(0).asString();
    String separator = args.size() > 1 ? args.get(1).asString() : "";
    if (separator.isEmpty()) {
      separator = " ";
    }
    if (separator.equals(" ")) {
      text = trimSpaceSep(text, ' ');
    }
    return new Split(text, separator, text.indexOf(separator));
  }

  /**
   * {@code repeat(str, n)}. {@code n} is {@code atoi()}-truncated. {@code n < 1}, or an empty
   * {@code str}, silently returns {@code ""}; {@code n == 1} returns {@code str} unchanged.
   * Otherwise concatenates {@code n} copies of {@code str} -- but functions.c bounds-checks {@code
   * str}'s length, {@code n} itself, and their product against {@code LBUF_SIZE - 1} (the same
   * {@link Lbuf#MAX_LENGTH} {@link #mid} uses) first, erroring {@link MushErrors#STRING_TOO_LONG}
   * if any is exceeded (oracle-verified {@code repeat(a,999999)}) -- checked in that order so the
   * multiplication only runs once both operands are individually known-small, no overflow handling
   * needed.
   */
  @MushFunction(name = "repeat")
  public static Value repeat(ExecutionContext ctx, Value str, Value n) {
    long times = n.atoi();
    String s = str.asString();
    if (times < 1 || s.isEmpty()) {
      return Value.of("");
    }
    if (times == 1) {
      return Value.of(s);
    }
    long len = s.length();
    if (len > Lbuf.MAX_LENGTH || times > Lbuf.MAX_LENGTH || len * times > Lbuf.MAX_LENGTH) {
      return Value.of(MushErrors.STRING_TOO_LONG);
    }
    return Value.of(s.repeat((int) times));
  }

  /**
   * {@code space(n)}. Empty/missing {@code n} returns a single space. Otherwise {@code n} is {@code
   * atoi()}-truncated, except for one asymmetric wrinkle matching functions.c's {@code fun_space}
   * exactly: if the lenient parse gives {@code < 1}, the result defaults to a single space
   * <b>unless</b> {@code n}'s raw text is a strict, cleanly-formatted integer literal (C's {@code
   * is_integer}, {@link CNumbers#isInteger}) <b>and</b> that value is exactly {@code 0} -- in which
   * case the result is {@code ""} (zero spaces), not one. So {@code space(0)} is {@code ""}, but
   * {@code space(-5)}/{@code space(abc)}/{@code space(0.0)} (not strictly-formatted, or non-zero)
   * are all a single space -- all oracle-verified. Output past Lbuf.SIZE-1 is silently truncated,
   * not an error (see {@link BuiltinSupport#pad}).
   */
  @MushFunction(name = "space")
  public static Value space(ExecutionContext ctx, Value n) {
    String s = n.asString();
    long num = s.isEmpty() ? 1 : n.atoi();
    if (num < 1 && !(CNumbers.isInteger(s) && num == 0)) {
      num = 1;
    }
    return pad("", ' ', num, 0);
  }

  /**
   * {@code center(str, width[, sep])}. {@code sep} defaults to space (see {@link
   * BuiltinSupport#parseFillChar}, strict one-char validation -- oracle-verified {@code
   * center(hi,6,xy)} errors {@link MushErrors#SEPARATOR_MUST_BE_ONE_CHARACTER}, unlike {@code
   * index()}'s laxer handling). {@code width} is {@code atoi()}-truncated. If {@code str}'s length
   * is already {@code >= width} (covers {@code width <= 0} automatically), returns {@code str}
   * unchanged -- never an error, never truncates (oracle-verified {@code center(hi,0)}/{@code
   * center(hi,-3)} both {@code "hi"}). Otherwise pads both sides with {@code sep}: {@code leadChars
   * = width/2 - len/2} (plain integer division both terms -- functions.c's literal {@code + .5}
   * float promotion is a no-op once truncated back to an int, so it's dropped here), {@code
   * trailChars = width - leadChars - len}. Output past Lbuf.SIZE-1 is silently truncated, not an
   * error (see {@link BuiltinSupport#pad}).
   */
  @MushFunction(name = "center", minArgs = 2, maxArgs = 3)
  public static Value center(ExecutionContext ctx, List<Value> args) {
    String s = args.get(0).asString();
    long width = args.get(1).atoi();
    char sep = sepArg(args, 2);
    long len = Ansi.visibleLength(s);
    // C clamps width before anything else, so an over-long width shifts the centering point
    // (oracle-verified: center(hi,8000) puts "hi" at offset 3998, as center(hi,7999) does)
    width = Math.min(width, Lbuf.MAX_LENGTH);
    if (len >= width) {
      return Value.of(s);
    }
    long leadChars = width / 2 - len / 2;
    long trailChars = width - leadChars - len;
    return pad(s, sep, leadChars, trailChars);
  }

  /** {@code EV_STRIP | EV_FCHECK | EV_EVAL}: how {@code columns()} evaluates its list again. */
  private static final EvalFlags COLUMNS_LIST_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  /**
   * {@code columns(list, width[, sep[, indent]])} ({@code funceval.c}): the list's elements in
   * columns of {@code width} visible characters -- cut ({@link Ansi#truncate}: codes before the cut
   * kept, a reset after an element that had any) or space-padded -- as many to a line as fit in 78
   * characters after {@code indent} spaces, each line ended by a CR/LF (the last one too). The line
   * starts with {@code indent} spaces too.
   *
   * <p>C evaluates {@code list} <em>again</em> ({@code EV_STRIP | EV_FCHECK | EV_EVAL}, with the
   * caller's {@code %0}-{@code %9}), and a {@code sep} longer than one character too ({@code
   * delim_check}'s eval mode), before checking it is one character. {@code width} and {@code
   * indent} are {@code atoi}s read as unsigned: an {@code indent} over 77 (negative included)
   * becomes 1, and a {@code width} below 1 or over 77, or over 78 with {@code indent}, is {@code
   * #-1 OUT OF RANGE}. An empty list gives {@code ""}, without the indent.
   */
  @MushFunction(name = "columns", minArgs = 2, maxArgs = 4)
  public static Value columns(ExecutionContext ctx, List<Value> args) {
    char sep = ' ';
    if (args.size() >= 3) {
      String raw = args.get(2).asString();
      String text =
          raw.length() <= 1
              ? raw
              : ctx.parser().parseCached(raw, EvalFlags.DEFAULT).evaluateExpression(ctx).asString();
      if (text.length() > 1) {
        throw new MushValueException(MushErrors.SEPARATOR_MUST_BE_ONE_CHARACTER);
      }
      sep = text.isEmpty() ? ' ' : text.charAt(0);
    }
    long number = Integer.toUnsignedLong(args.get(1).atoi());
    long indent = args.size() > 3 ? Integer.toUnsignedLong(args.get(3).atoi()) : 0;
    if (indent > 77) {
      indent = 1;
    }
    if (number < 1 || number > 77 || number + indent > 78) {
      throw new MushValueException(MushErrors.OUT_OF_RANGE);
    }
    String list =
        ctx.parser()
            .parseCached(args.get(0).asString(), COLUMNS_LIST_FLAGS)
            .evaluateExpression(ctx)
            .asString();
    String trimmed = trimSpaceSep(list, sep);
    if (trimmed.isEmpty()) {
      return Value.of("");
    }
    int width = (int) number;
    int perLine = (int) ((78 - indent) / number);
    StringBuilder out = new StringBuilder();
    appendSpaces(out, indent);
    boolean lineEnded = false;
    int column = 1;
    for (String element : splitTokens(trimmed, sep)) {
      int visible = Ansi.visibleLength(element);
      if (element.indexOf(Ansi.ESC) >= 0) {
        appendSafeStr(out, Ansi.truncate(element, width));
      } else {
        appendSafeStr(out, visible > width ? element.substring(0, width) : element);
      }
      if (visible < width) {
        appendSpaces(out, width - visible);
      }
      if (column % perLine == 0) {
        appendTruncating(out, "\r\n");
        lineEnded = true;
        appendSpaces(out, indent);
      } else {
        lineEnded = false;
      }
      column++;
    }
    if (!lineEnded) {
      appendTruncating(out, "\r\n");
    }
    return Value.of(out.toString());
  }

  /** {@code count} {@code safe_chr} spaces. */
  private static void appendSpaces(StringBuilder out, long count) {
    for (long i = 0; i < count && out.length() < Lbuf.MAX_LENGTH; i++) {
      out.append(' ');
    }
  }

  /**
   * {@code html_unescape(str)}: {@code &quot;}, {@code &lt;}, {@code &gt;} and {@code &amp;} back
   * to their characters. Any other {@code &} is dropped, as C's loop writes nothing for it. Not
   * comma-split.
   */
  @MushFunction(name = "html_unescape", catenateArgs = true)
  public static Value htmlUnescape(ExecutionContext ctx, Value str) {
    String s = str.asString();
    if (s.indexOf('&') < 0) {
      return str;
    }
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != '&') {
        out.append(c);
      } else if (s.startsWith("&quot;", i)) {
        out.append('"');
        i += 5;
      } else if (s.startsWith("&lt;", i)) {
        out.append('<');
        i += 3;
      } else if (s.startsWith("&gt;", i)) {
        out.append('>');
        i += 3;
      } else if (s.startsWith("&amp;", i)) {
        out.append('&');
        i += 4;
      }
    }
    return Value.of(out.toString());
  }

  /** {@code crypt_code}'s printable range: space to tilde, 95 characters. */
  private static final int CRYPT_LO = 32;

  private static final int CRYPT_HI = 126;
  private static final int CRYPT_MOD = 95;

  /**
   * {@code encrypt(text, code)}: {@code crypt_code}'s Vigenere shift over the printable characters
   * (space to tilde) of {@code text}, by the printable characters of {@code code}; other characters
   * and ANSI codes (ESC to the next {@code m}) pass through and don't use up a code character. An
   * empty text is empty, a code without printable characters leaves the text as it is.
   */
  @MushFunction(name = "encrypt")
  public static Value encrypt(ExecutionContext ctx, Value text, Value code) {
    return cryptCode(text.asString(), code.asString(), true);
  }

  /** {@code decrypt(text, code)}: undoes {@link #encrypt}. */
  @MushFunction(name = "decrypt")
  public static Value decrypt(ExecutionContext ctx, Value text, Value code) {
    return cryptCode(text.asString(), code.asString(), false);
  }

  private static Value cryptCode(String text, String rawCode, boolean encrypt) {
    if (text.isEmpty()) {
      return Value.of("");
    }
    String code = crunchCode(rawCode);
    if (code.isEmpty()) {
      return Value.of(text);
    }
    StringBuilder out = new StringBuilder(text.length());
    int q = 0;
    int i = 0;
    while (i < text.length()) {
      char c = text.charAt(i);
      if (c >= CRYPT_LO && c <= CRYPT_HI) {
        int k = code.charAt(q);
        int shifted =
            encrypt
                ? ((c - CRYPT_LO) + (k - CRYPT_LO)) % CRYPT_MOD
                : ((c - k) + 2 * CRYPT_MOD) % CRYPT_MOD;
        out.append((char) (shifted + CRYPT_LO));
        i++;
        q = q + 1 == code.length() ? 0 : q + 1;
      } else if (c == Ansi.ESC) {
        int end = text.indexOf('m', i);
        end = end < 0 ? text.length() : end + 1;
        out.append(text, i, end);
        i = end;
      } else {
        out.append(c);
        i++;
      }
    }
    return Value.of(out.toString());
  }

  /** {@code crunch_code}: only the printable characters of {@code code}, ANSI codes left out. */
  private static String crunchCode(String code) {
    StringBuilder out = new StringBuilder(code.length());
    int i = 0;
    while (i < code.length()) {
      char c = code.charAt(i);
      if (c >= CRYPT_LO && c <= CRYPT_HI) {
        out.append(c);
        i++;
      } else if (c == Ansi.ESC) {
        int end = code.indexOf('m', i);
        i = end < 0 ? code.length() : end + 1;
      } else {
        i++;
      }
    }
    return out.toString();
  }

  /** {@code BEEP_CHAR}. */
  private static final Value BEL = Value.of(String.valueOf((char) 7));

  /** {@code beep()}: the BEL character. Wizards only ({@code CA_WIZARD}). */
  @MushFunction(name = "beep")
  public static Value beep(ExecutionContext ctx) {
    if (!AttributeAccess.isWizard(ctx.database(), ctx.getExecutor())) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    return BEL;
  }
}
