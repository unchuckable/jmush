package com.github.unchuckable.jmush.sql;

import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;

/** {@code @sql}, {@code @sqlconnect} and {@code @sqldisconnect} ({@code predicates.c}). */
public final class SqlCommands {

  private SqlCommands() {}

  /** {@code do_sql}: the query's fields, one message each. */
  @MushCommand(name = "@sql", perms = CommandAccess.SQL_OK, callSequence = CallSequence.ONE_ARG)
  static void sql(ExecutionContext ctx, MushObject player, String query) {
    SqlConnection.of(ctx.database()).query(ctx, player, query, null, " ", " ");
  }

  /** {@code do_sql_connect}. */
  @MushCommand(
      name = "@sqlconnect",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.NO_ARGS)
  static void connect(ExecutionContext ctx, MushObject player) {
    Notify.notify(
        ctx,
        player,
        SqlConnection.of(ctx.database()).init()
            ? "Database connection succeeded."
            : "Database connection attempt failed.");
  }

  /** {@code sql_shutdown}, quietly. */
  @MushCommand(
      name = "@sqldisconnect",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.NO_ARGS)
  static void disconnect(ExecutionContext ctx) {
    SqlConnection.of(ctx.database()).shutdown();
  }
}
