package com.github.unchuckable.jmush.sql;

import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.builtin.Separators;
import java.util.List;

/** {@code sql()} ({@code funceval.c}). */
public final class SqlFunctions {

  private SqlFunctions() {}

  /**
   * {@code sql(<statement>[, <row delimiter>[, <field delimiter>]])}: the rows, by default
   * space-separated, fields by the row delimiter unless given their own. Delimiters are checked
   * before the query runs ({@code delim_check} with {@code @@} and {@code %r}).
   */
  @MushFunction(name = "sql", minArgs = 1, maxArgs = 3, perms = CommandAccess.SQL_OK)
  static Value sql(ExecutionContext ctx, List<Value> args) {
    String rows = args.size() > 1 ? Separators.output(args.get(1)) : " ";
    String fields = args.size() > 2 ? Separators.output(args.get(2)) : rows;
    StringBuilder out = new StringBuilder();
    SqlConnection.of(ctx.database())
        .query(ctx, ctx.getExecutor(), args.get(0).asString(), out, rows, fields);
    return Value.of(out.toString());
  }
}
