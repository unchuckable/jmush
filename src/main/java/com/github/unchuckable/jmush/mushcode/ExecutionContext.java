package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.List;

/**
 * One evaluation's view: who is evaluating, on whose behalf, with which arguments -- the parameters
 * of {@code eval.c}'s {@code exec(..., player, cause, ..., cargs, ncargs)} -- plus the {@link
 * CommandState} shared by every evaluation of the same command.
 *
 * <ul>
 *   <li><b>Executor</b> ({@code %!}, C's {@code player}): the object whose code is running, and
 *       whose permissions apply. {@code u(obj/attr)} evaluates with {@code obj} as the executor.
 *   <li><b>Enactor</b> ({@code %#}/{@code %n}, C's {@code cause}): the object that caused the
 *       command. Unchanged through nested evaluations. (TinyMUSH 3.0 has no separate caller, {@code
 *       %@}.)
 *   <li><b>Arguments</b> ({@code %0}-{@code %9}, C's {@code cargs}): e.g. the arguments after the
 *       attribute in {@code u(attr, a, b)}. Empty for a top-level command evaluation, so {@code %0}
 *       is {@code ""} there (oracle-verified).
 * </ul>
 *
 * <p>Immutable: {@link #withFrame} makes the context for a nested evaluation, sharing this one's
 * {@code CommandState}.
 */
public final class ExecutionContext {

  private final Database database;
  private final CommandState command;
  private final MushObject executor;
  private final MushObject enactor;
  private final List<Value> arguments;

  private ExecutionContext(
      Database database,
      CommandState command,
      MushObject executor,
      MushObject enactor,
      List<Value> arguments) {
    this.database = database;
    this.command = command;
    this.executor = executor;
    this.enactor = enactor;
    this.arguments = List.copyOf(arguments);
  }

  /**
   * The context for evaluating a command typed by {@code player} in {@code database} -- executor
   * and enactor both, with no arguments and a fresh {@link CommandState}.
   */
  public static ExecutionContext forCommand(Database database, MushObject player) {
    return new ExecutionContext(database, new CommandState(), player, player, List.of());
  }

  /**
   * {@link #forCommand(Database, MushObject)} in a fresh, empty database -- for evaluations that
   * don't look up other objects (attribute inheritance then just finds nothing beyond {@code
   * player} itself).
   */
  public static ExecutionContext forCommand(MushObject player) {
    return forCommand(new Database(), player);
  }

  /** Like {@link #forCommand(MushObject)}, with non-default function limits. */
  public static ExecutionContext forCommand(MushObject player, CommandState.Limits limits) {
    return new ExecutionContext(
        new Database(), new CommandState(limits), player, player, List.of());
  }

  /**
   * The context for a nested evaluation (e.g. {@code u()}): a different executor and arguments, the
   * same enactor, database and {@link CommandState}.
   */
  public ExecutionContext withFrame(MushObject newExecutor, List<Value> newArguments) {
    return new ExecutionContext(database, command, newExecutor, enactor, newArguments);
  }

  public Database database() {
    return database;
  }

  public CommandState command() {
    return command;
  }

  public MushObject getExecutor() {
    return executor;
  }

  public MushObject getEnactor() {
    return enactor;
  }

  /** Argument {@code %<index>}, or {@code ""} if there are fewer arguments than that. */
  public Value getArgument(int index) {
    return index >= 0 && index < arguments.size() ? arguments.get(index) : Value.of("");
  }

  public int argumentCount() {
    return arguments.size();
  }
}
