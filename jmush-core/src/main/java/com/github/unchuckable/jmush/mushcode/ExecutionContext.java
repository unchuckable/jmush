package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Perspective;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
public final class ExecutionContext implements Perspective {

  private final MushcodeParser parser;
  private final Database database;
  private final CommandState command;
  private final MushObject executor;
  private final MushObject enactor;
  private final List<Value> arguments;

  private ExecutionContext(
      MushcodeParser parser,
      Database database,
      CommandState command,
      MushObject executor,
      MushObject enactor,
      List<Value> arguments) {
    this.parser = parser;
    this.database = database;
    this.command = command;
    this.executor = executor;
    this.enactor = enactor;
    this.arguments = List.copyOf(arguments);
  }

  /**
   * The context for evaluating a command typed by {@code player} -- executor and enactor both -- in
   * a fresh, empty database with C's default configuration and no parser. Shorthand for {@code
   * builder().player(player).build()}; use {@link #builder()} for anything more.
   */
  public static ExecutionContext forCommand(MushObject player) {
    return builder().player(player).build();
  }

  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a top-level (command) context: a fresh {@link CommandState}, no arguments. Defaults: a
   * new empty {@link Database}; no parser (functions that evaluate attribute text then can't run);
   * function limits and {@code output_limit} from the database's config. There is no default
   * executor or enactor: set both, or {@link #player}.
   */
  public static final class Builder {
    private MushcodeParser parser;
    private Database database;
    private MushObject executor;
    private MushObject enactor;
    private CommandState.Limits limits;
    private List<Value> arguments = List.of();
    private CommandState.Sink sink;

    private Builder() {}

    /** The command's arguments ({@code %0}-{@code %9}): empty for a typed command. */
    public Builder arguments(List<Value> arguments) {
      this.arguments = arguments;
      return this;
    }

    public Builder parser(MushcodeParser parser) {
      this.parser = parser;
      return this;
    }

    public Builder database(Database database) {
      this.database = database;
      return this;
    }

    /** The player typing the command: executor and enactor both. */
    public Builder player(MushObject player) {
      this.executor = player;
      this.enactor = player;
      return this;
    }

    public Builder executor(MushObject executor) {
      this.executor = executor;
      return this;
    }

    public Builder enactor(MushObject enactor) {
      this.enactor = enactor;
      return this;
    }

    /**
     * Overrides the config's {@code function_invocation_limit}/{@code function_recursion_limit}.
     */
    public Builder limits(CommandState.Limits limits) {
      this.limits = limits;
      return this;
    }

    /** Where the command's messages go (see {@link CommandState#setSink}); default: queued. */
    public Builder sink(CommandState.Sink sink) {
      this.sink = sink;
      return this;
    }

    /**
     * @throws NullPointerException if the executor or the enactor wasn't set
     */
    public ExecutionContext build() {
      Objects.requireNonNull(executor, "executor (or player) must be set");
      Objects.requireNonNull(enactor, "enactor (or player) must be set");
      Database db = database != null ? database : new Database();
      CommandState.Limits effective =
          limits != null
              ? limits
              : new CommandState.Limits(
                  db.config().functionInvocationLimit(), db.config().functionRecursionLimit());
      CommandState state = new CommandState(effective, db.config().outputLimit());
      state.setOrigin(executor.getDbRef(), enactor.getDbRef());
      state.setSink(sink);
      return new ExecutionContext(parser, db, state, executor, enactor, arguments);
    }
  }

  /**
   * The context for a nested evaluation (e.g. {@code u()}): a different executor and arguments, the
   * same enactor, database and {@link CommandState}.
   */
  public ExecutionContext withFrame(MushObject newExecutor, List<Value> newArguments) {
    return withFrame(newExecutor, enactor, newArguments);
  }

  /**
   * A nested evaluation with a different enactor too -- {@code get_eval()} and the two-argument
   * {@code eval()} make the caller's executor the new enactor.
   */
  public ExecutionContext withFrame(
      MushObject newExecutor, MushObject newEnactor, List<Value> newArguments) {
    return new ExecutionContext(parser, database, command, newExecutor, newEnactor, newArguments);
  }

  /**
   * The parser for evaluating attribute text.
   *
   * @throws IllegalStateException if this context was made without one
   */
  public MushcodeParser parser() {
    if (parser == null) {
      throw new IllegalStateException("no parser in this ExecutionContext");
    }
    return parser;
  }

  /** {@code could_doit} evaluated in this command (see {@link Locks#couldDoit}). */
  @Override
  public boolean couldDoit(MushObject player, MushObject thing, AttributeDefinition lock) {
    return Locks.couldDoit(this, player, thing, lock);
  }

  @Override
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

  /** The arguments {@code %0}-{@code %9} (C's {@code cargs}), unmodifiable. */
  public List<Value> getArguments() {
    return arguments;
  }

  public int argumentCount() {
    return arguments.size();
  }

  /**
   * The arguments as text: what a command queues as its entry's {@code cargs} ({@code CS_CMDARG}).
   */
  public List<String> argumentTexts() {
    List<String> texts = new ArrayList<>(arguments.size());
    for (Value argument : arguments) {
      texts.add(argument.asString());
    }
    return texts;
  }
}
