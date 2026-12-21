package com.github.unchuckable.jmush.sql;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;

/**
 * The SQL connection ({@code db_mysql.c}): {@code @sql}, {@code sql()} (God or the {@code use_sql}
 * power), {@code @sqlconnect} and {@code @sqldisconnect} (wizards). It claims C's {@code sql_host},
 * {@code sql_database}, {@code sql_username}, {@code sql_password} and {@code sql_reconnect}, plus
 * jmush's {@code sql_options} and {@code sql_timeout}, and connects when installed, as C's server
 * does at startup (without a database configured it doesn't try).
 */
public final class SqlModule implements MushModule {

  private final SqlBackend backend;
  private final SqlConnection.Sleeper sleeper;

  /** The server's module, over MariaDB Connector/J. */
  public SqlModule() {
    this(new MariaDbBackend(), null);
  }

  /** A module over {@code backend}, waiting between connection attempts with {@code sleeper}. */
  SqlModule(SqlBackend backend, SqlConnection.Sleeper sleeper) {
    this.backend = backend;
    this.sleeper = sleeper;
  }

  @Override
  public String name() {
    return "sql";
  }

  @Override
  public void install(ModuleContext context) {
    context.setting("sql_reconnect"); // read live
    SqlConnection connection =
        new SqlConnection(
            context.database(),
            backend,
            sleeper,
            new SqlConnection.Settings(
                context.setting("sql_host"),
                context.setting("sql_database"),
                context.setting("sql_username"),
                context.setting("sql_password"),
                context.setting(
                    "sql_options",
                    "",
                    "jmush only (module sql): driver options for the connection, as URL parameters"
                        + " (name=value&name=value), e.g. sslMode=verify-full"),
                CNumbers.atoi(
                    context.setting(
                        "sql_timeout",
                        "0",
                        "jmush only (module sql): seconds a query may run before it is cancelled;"
                            + " 0 waits as long as it takes, as C does"))));
    context.state(SqlConnection.class, connection);
    context.commands(SqlCommands.class);
    context.functions(SqlFunctions.class);
    connection.init();
  }
}
