package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.isInteger;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Regexp;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.List;

/**
 * {@code regmatch()} and {@code regparse()} ({@code funceval.c}), on C's own regular expressions
 * ({@link Regexp}, Henry Spencer's engine). A pattern that doesn't compile notifies the executor
 * with C's {@code regexp_errbuf} message. Both hand out the match's groups by position: {@code $0}
 * is the whole match, {@code $1}-{@code $9} the parenthesized groups -- empty when there was no
 * match or the group didn't take part.
 */
public final class RegexpFunctions {

  private RegexpFunctions() {
    // static provider class, do not instantiate
  }

  /** {@code list2arr(arr, NSUBEXP, list, ' ')}: at most ten space-separated names. */
  private static List<String> targets(String list) {
    List<String> names = splitTokens(trimSpaceSep(list, ' '), ' ');
    return names.size() > Regexp.NSUBEXP ? names.subList(0, Regexp.NSUBEXP) : names;
  }

  /** Compiles {@code pattern}, or notifies the executor of C's error and returns null. */
  private static Regexp compile(ExecutionContext ctx, String pattern) {
    try {
      return Regexp.compile(pattern);
    } catch (Regexp.RegexpException e) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), e.getMessage());
      return null;
    }
  }

  private static String group(Regexp.Match match, int n) {
    String text = match == null ? null : match.group(n);
    return text == null ? "" : text;
  }

  /**
   * {@code regmatch(string, pattern[, registers])}: {@code 1} if {@code pattern} matches somewhere
   * in {@code string}, else {@code 0}. The {@code n}th entry of {@code registers} names the {@code
   * %q} register that gets {@code $n}; an entry that isn't 0-9 (C uses {@code -1}) skips it.
   */
  @MushFunction(name = "regmatch", minArgs = 2, maxArgs = 3)
  public static Value regmatch(ExecutionContext ctx, List<Value> args) {
    Regexp re = compile(ctx, args.get(1).asString());
    if (re == null) {
      return Value.of("0");
    }
    Regexp.Match match = re.exec(args.get(0).asString());
    if (args.size() == 3) {
      List<String> registers = targets(args.get(2).asString());
      for (int i = 0; i < registers.size(); i++) {
        String register = registers.get(i);
        int q = !register.isEmpty() && isInteger(register) ? Value.of(register).atoi() : -1;
        if (q >= 0 && q < CommandState.REGISTER_COUNT) {
          ctx.command().setRegister(q, Value.of(group(match, i)));
        }
      }
    }
    return Value.of(match == null ? "0" : "1");
  }

  /**
   * {@code regparse(string, pattern, variables)}: like {@link #regmatch}'s registers, but into the
   * executor's x-variables named by {@code variables} -- set to {@code $n}, or deleted when it's
   * empty. Returns nothing.
   */
  @MushFunction(name = "regparse")
  public static Value regparse(ExecutionContext ctx, Value string, Value pattern, Value names) {
    Regexp re = compile(ctx, pattern.asString());
    if (re == null) {
      return Value.of("");
    }
    Regexp.Match match = re.exec(string.asString());
    List<String> variables = targets(names.asString());
    for (int i = 0; i < variables.size(); i++) {
      VariableFunctions.setVariable(ctx, ctx.getExecutor(), variables.get(i), group(match, i));
    }
    return Value.of("");
  }
}
