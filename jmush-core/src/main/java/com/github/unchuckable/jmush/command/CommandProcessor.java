package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.RequestContext;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;

/**
 * {@code command.c}'s {@code process_command} and {@code process_cmdent}: one command line, run as
 * one command (fresh function limits and registers, see {@link
 * com.github.unchuckable.jmush.mushcode.CommandState}).
 *
 * <p>The line loses its leading spaces ({@code %c} keeps that form), is space-compressed ({@code
 * space_compress}), then tried in C's order: a single-character lead-in ({@code "}, {@code :},
 * {@code ;}, {@code \\}, {@code &}, ...); the built-in table (the first word, lowercased, with
 * {@code /switches}); else the line is evaluated (its side effects happen, as in C), {@code
 * $}-commands are searched for with it ({@link UserCommands}) after enter/leave aliases, and {@code
 * Huh?} answers if none matched. {@code home} and exits come before the table; modules' line
 * handlers (the comsys's channel aliases) after the lead-ins.
 *
 * <p>For a matched command, {@code process_cmdent} checks the invoker's type and permissions,
 * collects the switches (a unique switch at most once, unknown ones refused), and prepares the
 * arguments per the command's {@link CallSequence}: a two-argument command's first argument is
 * always evaluated; the second (or the only one) is evaluated if the command says so, or if it
 * isn't interactive and doesn't forbid it -- so a queued {@code think} evaluates twice, as in C.
 */
public final class CommandProcessor {

  /** What an unmatched command answers. */
  static final String HUH_MESSAGE = "Huh?  (Type \"help\" for help.)";

  /** {@code MAX_ARG}: how many arguments a list-style command takes. */
  static final int MAX_ARG = 100;

  /** {@code EV_EVAL | EV_FCHECK | EV_TOP | EV_STRIP}: how command arguments are evaluated. */
  private static final EvalFlags ARGUMENT_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  private final CommandTable table;
  private final MushcodeParser parser;
  private final Database db;
  private final Modules modules;
  private CommandState.Sink sink;
  // for the crash report: the last command that started
  private MushObject lastPlayer;
  private String lastCommand;

  public CommandProcessor(CommandTable table, MushcodeParser parser, Database db) {
    this(table, parser, db, Modules.NONE);
  }

  /** A processor whose lines {@code modules}' line handlers see first (after the lead-ins). */
  public CommandProcessor(CommandTable table, MushcodeParser parser, Database db, Modules modules) {
    this.table = table;
    this.parser = parser;
    this.db = db;
    this.modules = modules;
    // for code that runs without the processor at hand, such as object destruction
    db.setExtension(Modules.class, modules);
    // for commands that need the processor itself (@admin's table changes, @kick's queue run)
    db.setExtension(CommandProcessor.class, this);
  }

  /** The built-in command table ({@code @admin} changes it). */
  public CommandTable table() {
    return table;
  }

  /** The game's installed modules. */
  public Modules modules() {
    return modules;
  }

  /** Where every later command's messages go (a server's connections); null: kept in its state. */
  public CommandProcessor setSink(CommandState.Sink sink) {
    this.sink = sink;
    return this;
  }

  /** The database commands run against. */
  public Database database() {
    return db;
  }

  /** The parser commands evaluate with. */
  public MushcodeParser parser() {
    return parser;
  }

  /**
   * A context for something the game does outside a command (a connection announcing itself):
   * {@code player} as executor and enactor, messages going where commands' go.
   */
  public ExecutionContext context(MushObject player) {
    return ExecutionContext.builder().parser(parser).database(db).player(player).sink(sink).build();
  }

  /** A typed command: {@code player} is executor and enactor, no arguments. */
  public ExecutionContext typed(MushObject player, String command) {
    return process(player, player, true, command, List.of());
  }

  /**
   * {@code process_command(player, cause, interactive, command, args, nargs)}; returns the
   * command's context, whose {@link com.github.unchuckable.jmush.mushcode.CommandState} holds what
   * was delivered to whom.
   */
  public ExecutionContext process(
      MushObject player, MushObject cause, boolean interactive, String command, List<Value> args) {
    return process(player, cause, interactive, command, args, "", false);
  }

  /**
   * {@link #process} as part of a pipe ({@code cmd;|cmd}): {@code pipeInput} is {@code %|}, and
   * with {@code capture} what {@code player} is told is captured, for {@code
   * ctx.command().pipeOutput()}, instead of delivered.
   */
  public ExecutionContext process(
      MushObject player,
      MushObject cause,
      boolean interactive,
      String command,
      List<Value> args,
      String pipeInput,
      boolean capture) {
    return process(player, cause, interactive, command, args, pipeInput, capture, null);
  }

  /** {@link #process} for a queue entry that runs for {@code request} (null: none). */
  public ExecutionContext process(
      MushObject player,
      MushObject cause,
      boolean interactive,
      String command,
      List<Value> args,
      String pipeInput,
      boolean capture,
      RequestContext request) {
    ExecutionContext ctx =
        ExecutionContext.builder()
            .parser(parser)
            .database(db)
            .executor(player)
            .enactor(cause)
            .arguments(args)
            .sink(sink)
            .build();
    ctx.command().setPipeInput(pipeInput);
    ctx.command().setRequest(request);
    if (capture) {
      ctx.command().startPipe(player.getDbRef());
    }
    // C's registers are global: a command starts with what the last one left, until the queue
    // runs (isolated_registers: typed commands start empty and leave nothing)
    if (interactive) {
      db.queue().beginSlot();
    }
    boolean shared = !(interactive && db.config().isolatedRegisters());
    if (shared) {
      ctx.command().loadRegisters(db.queue().registers());
    }
    run(ctx, player, cause, interactive, command);
    if (shared) {
      db.queue().setRegisters(ctx.command().registerTexts());
    }
    return ctx;
  }

  private void run(
      ExecutionContext ctx,
      MushObject player,
      MushObject cause,
      boolean interactive,
      String command) {
    if (!MushObject.isGood(player)) {
      return;
    }
    MushObject owner = db.get(player.getOwner());
    if (player.hasFlag(Flag.GOING)
        || (player.hasFlag(Flag.HALTED)
            && !(player.getType() == ObjectType.PLAYER && interactive))) {
      Notify.notify(
          ctx, owner, "Attempt to execute command by halted object #" + player.getDbRef().number());
      return;
    }
    if (player.hasFlag(Flag.VERBOSE)) {
      Notify.notify(ctx, owner, player.getName() + "] " + command);
    }
    lastPlayer = player;
    lastCommand = command;
    LogCategory category =
        player.hasFlag(Flag.SUSPECT) ? LogCategory.SUSPECT_COMMANDS : LogCategory.ALL_COMMANDS;
    if (GameLog.enabled(db.config(), category)) {
      logCommand(category, player, command);
    }
    String preserved = CLocale.stripLeading(command);
    ctx.command().setCurrentCommand(preserved);
    String line = db.config().spaceCompress() ? CLocale.compressSpaces(preserved) : preserved;

    if (!line.isEmpty()) {
      CommandEntry leadin = table.prefix(line.charAt(0));
      if (leadin != null) {
        processCmdent(ctx, leadin, null, interactive, line, line);
        return;
      }
    }

    // where C 3.0 checks comsys channel aliases
    if (modules.handleLine(ctx, line)) {
      return;
    }

    // home and exit names come before the table; C allows no hooks on them
    if (MoveCommands.typedHome(ctx, line)
        || MoveCommands.typedExit(ctx, line, table.builtin("goto"))) {
      return;
    }

    int wordEnd = CLocale.skipNonSpace(line, 0);
    String word = CLocale.toLower(line.substring(0, wordEnd));
    String arg = line.substring(CLocale.skipSpace(line, wordEnd));
    String switches = null;
    int slash = word.indexOf('/');
    if (slash >= 0) {
      switches = word.substring(slash + 1);
      word = word.substring(0, slash);
    }
    CommandEntry entry = table.lookup(word);
    if (entry != null) {
      String unparsed = line;
      if (db.config().spaceCompress() && entry.has(CallSequence.NOSQUISH)) {
        unparsed = preserved;
        int a = CLocale.skipNonSpace(preserved, 0);
        arg = a < preserved.length() ? preserved.substring(a + 1) : "";
      }
      processCmdent(ctx, entry, switches, interactive, arg, unparsed);
      return;
    }

    // the evaluated line is what enter/leave aliases and $-commands match (its side effects
    // stand); NOPARSE $-commands get it as typed
    String evaluated = evaluateStripped(ctx, line);
    if (MoveCommands.typedAlias(ctx, evaluated, table.builtin("enter"), table.builtin("leave"))) {
      return;
    }
    if (UserCommands.search(ctx, player, evaluated, preserved, line)) {
      return;
    }
    Notify.notify(ctx, player, HUH_MESSAGE);
    if (GameLog.enabled(db.config(), LogCategory.BAD_COMMANDS)) {
      logCommand(LogCategory.BAD_COMMANDS, player, command);
    }
  }

  /**
   * The command that started last and who ran it ({@code Name(#n): command}), {@code null} before
   * any: for C's {@code report()} when the server fails, it is the failing command or its innermost
   * nested one.
   */
  public String lastCommand() {
    MushObject player = lastPlayer;
    return player == null ? null : GameLog.object(player) + ": " + lastCommand;
  }

  /** A command entry: who, where and what (the command and suspect ones, and Huh?s). */
  void logCommand(LogCategory category, MushObject player, String command) {
    GameLog.at(db.config(), category)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("location", GameLog.object(db.get(player.getLocation())))
        .addKeyValue("command", command)
        .log("command");
  }

  /** {@code process_cmdent}: see the class description. */
  void processCmdent(
      ExecutionContext ctx,
      CommandEntry entry,
      String switches,
      boolean interactive,
      String arg,
      String unparsed) {
    MushObject player = ctx.getExecutor();
    int perms = entry.perms();
    if (CommandAccess.invalidObjectType(player, perms)) {
      Notify.notify(ctx, player, "Command incompatible with invoker type.");
      return;
    }
    if (!CommandAccess.check(db, player, perms)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (CommandAccess.buildingRefused(db, player, perms)) {
      Notify.notify(ctx, player, "Sorry, building is not allowed now.");
      return;
    }
    if ((perms & CommandAccess.GBL_INTERP) != 0 && !db.isEnabled(ControlFlag.INTERPRET)) {
      Notify.notify(ctx, player, "Sorry, queueing and triggering are not allowed now.");
      return;
    }
    int key = entry.key() & ~Switch.MULTIPLE;
    boolean unique = (key & Switch.GOT_UNIQUE) != 0;
    key &= ~Switch.GOT_UNIQUE;
    if (switches != null && !entry.switches().isEmpty()) {
      String rest = switches;
      while (rest != null) {
        int slash = rest.indexOf('/');
        String name = slash < 0 ? rest : rest.substring(0, slash);
        rest = slash < 0 ? null : rest.substring(slash + 1);
        Switch sw = entry.findSwitch(name);
        if (sw == null) {
          Notify.notify(
              ctx,
              player,
              "Unrecognized switch '" + name + "' for command '" + entry.name() + "'.");
          return;
        }
        if (!CommandAccess.check(db, player, sw.perms())) {
          Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
          return;
        }
        if (!sw.isMultiple()) {
          if (unique) {
            Notify.notify(ctx, player, "Illegal combination of switches.");
            return;
          }
          unique = true;
        }
        key |= sw.bits();
      }
    } else if (switches != null && !entry.has(CallSequence.ADDED)) {
      Notify.notify(ctx, player, "Command " + entry.name() + " does not take switches.");
      return;
    }

    // from here on something runs: the hooks around it (never an added command's)
    CommandHooks hooks = entry.has(CallSequence.ADDED) ? null : table.hooks(entry);
    CommandHooks.run(ctx, hooks, true);
    dispatch(ctx, entry, switches, key, interactive, arg, unparsed);
    CommandHooks.run(ctx, hooks, false);
  }

  /** {@code process_cmdent} past the checks: the arguments prepared, the handler called. */
  private void dispatch(
      ExecutionContext ctx,
      CommandEntry entry,
      String switches,
      int key,
      boolean interactive,
      String arg,
      String unparsed) {

    // C's interp: EV_EVAL (evaluate, always with EV_STRIP) or a ParseTo mask for unevaluated text
    boolean eval = false;
    int interp;
    if (entry.has(CallSequence.INTERP) && (key & Switch.NOEVAL) != 0) {
      interp = ParseTo.STRIP;
      key &= ~Switch.NOEVAL;
    } else if (entry.has(CallSequence.INTERP)
        || !(interactive || entry.has(CallSequence.NOINTERP))) {
      eval = true;
      interp = ParseTo.STRIP;
    } else if (entry.has(CallSequence.STRIP)) {
      interp = ParseTo.STRIP;
    } else if (entry.has(CallSequence.STRIP_AROUND)) {
      interp = ParseTo.STRIP_AROUND;
    } else {
      interp = 0;
    }

    boolean compress = db.config().spaceCompress();
    switch (entry.callSequence() & CallSequence.NARG_MASK) {
      case CallSequence.NO_ARGS ->
          entry.handler().handle(call(ctx, key, "", "", List.of(), unparsed));
      case CallSequence.ONE_ARG -> {
        if (entry.has(CallSequence.UNPARSE)) {
          entry.handler().handle(call(ctx, key, unparsed, "", List.of(), unparsed));
          return;
        }
        if (entry.handler() instanceof AddedCommand added) {
          // C cuts the argument with parse_to, which changes nothing it uses, and evaluates none
          added.run(ctx, entry, switches, unparsed);
          return;
        }
        String buf1 =
            eval ? evaluateStripped(ctx, arg) : new ParseTo(arg, compress).next('\0', interp);
        entry.handler().handle(call(ctx, key, buf1, "", List.of(), unparsed));
      }
      default -> {
        ParseTo cursor = new ParseTo(arg, compress);
        String raw1 = cursor.next('=', ParseTo.STRIP_TS);
        String rest = cursor.done() ? "" : cursor.rest();
        String buf1 = evaluateStripped(ctx, raw1);
        if (entry.has(CallSequence.ARGV)) {
          List<String> args =
              parseArglist(ctx, rest, eval, interp | ParseTo.STRIP_LS | ParseTo.STRIP_TS);
          entry.handler().handle(call(ctx, key, buf1, "", args, unparsed));
        } else {
          String buf2;
          if (eval) {
            buf2 = evaluateStripped(ctx, rest);
          } else if (entry.has(CallSequence.UNPARSE)) {
            buf2 = new ParseTo(rest, compress).next('\0', interp | ParseTo.NO_COMPRESS);
          } else {
            buf2 =
                new ParseTo(rest, compress)
                    .next('\0', interp | ParseTo.STRIP_LS | ParseTo.STRIP_TS);
          }
          entry.handler().handle(call(ctx, key, buf1, buf2, List.of(), unparsed));
        }
      }
    }
  }

  private static CommandCall call(
      ExecutionContext ctx, int key, String arg1, String arg2, List<String> args, String unparsed) {
    return new CommandCall(ctx, key, arg1, arg2, args, unparsed);
  }

  /**
   * The processor running {@code db}'s commands (it registers itself on the database when made):
   * for commands that run commands, or read or change the command table.
   */
  public static CommandProcessor of(Database db) {
    CommandProcessor processor = find(db);
    if (processor == null) {
      throw new IllegalStateException("no command processor for this database");
    }
    return processor;
  }

  /**
   * {@link #of}, or {@code null} without a processor -- for what may also run outside commands,
   * such as functions evaluated by a bare parser.
   */
  public static CommandProcessor find(Database db) {
    return db.extension(CommandProcessor.class);
  }

  /**
   * {@code parse_arglist(..., '\\0', eval, ...)}: the text split at top-level commas into at most
   * {@link #MAX_ARG} arguments (the last takes the rest), each cut with the {@link ParseTo} mask
   * {@code interp}, then evaluated if {@code eval}.
   */
  private List<String> parseArglist(ExecutionContext ctx, String text, boolean eval, int interp) {
    List<String> args = ParseTo.arglist(text, db.config().spaceCompress(), interp, MAX_ARG);
    if (eval) {
      args.replaceAll(piece -> evaluateStripped(ctx, piece));
    }
    return args;
  }

  /**
   * {@code exec(..., EV_EVAL | EV_FCHECK | EV_TOP | EV_STRIP, ...)} in the command's context, its
   * arguments included.
   */
  private static String evaluateStripped(ExecutionContext ctx, String text) {
    return evaluate(ctx, text, ARGUMENT_FLAGS);
  }

  /**
   * {@code text} evaluated in {@code ctx} with {@code flags}: a command line or argument, parsed
   * afresh each time (not through the parse cache).
   */
  static String evaluate(ExecutionContext ctx, String text, EvalFlags flags) {
    return ctx.parser().evaluateUncached(ctx, text, flags).asString();
  }
}
