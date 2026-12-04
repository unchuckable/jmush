package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code command.c}'s {@code process_command} and {@code process_cmdent}: one command line, run as
 * one command (fresh function limits and registers, see {@link
 * com.github.unchuckable.jmush.mushcode.CommandState}).
 *
 * <p>The line loses its leading spaces ({@code %c} keeps that form), is space-compressed ({@code
 * space_compress}), then tried in C's order: a single-character lead-in ({@code "}, {@code :},
 * {@code ;}, {@code \\}, {@code &}, ...); the built-in table (the first word, lowercased, with
 * {@code /switches}); else the line is evaluated (its side effects happen, as in C) and {@code
 * Huh?} answers. Not yet in that order: comsys channel aliases, {@code home}, exits, enter/leave
 * aliases and {@code $}-commands -- they come with movement and the queue.
 *
 * <p>For a matched command, {@code process_cmdent} checks the invoker's type and permissions,
 * collects the switches (a unique switch at most once, unknown ones refused), and prepares the
 * arguments per the command's {@link CallSequence}: a two-argument command's first argument is
 * always evaluated; the second (or the only one) is evaluated if the command says so, or if it
 * isn't interactive and doesn't forbid it -- so a queued {@code think} evaluates twice, as in C.
 */
public final class CommandProcessor {

  /** {@code NOPERM_MESSAGE}. */
  static final String NOPERM_MESSAGE = "Permission denied.";

  /** What an unmatched command answers. */
  static final String HUH_MESSAGE = "Huh?  (Type \"help\" for help.)";

  /** {@code MAX_ARG}: how many arguments a list-style command takes. */
  static final int MAX_ARG = 100;

  /** jmush's bit for C's {@code EV_EVAL} in an interpretation mask of {@link ParseTo} bits. */
  private static final int EVAL = 0x1000;

  private final CommandTable table;
  private final MushcodeParser parser;
  private final Database db;
  private CommandState.Sink sink;

  public CommandProcessor(CommandTable table, MushcodeParser parser, Database db) {
    this.table = table;
    this.parser = parser;
    this.db = db;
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
    ExecutionContext ctx =
        ExecutionContext.builder()
            .parser(parser)
            .database(db)
            .executor(player)
            .enactor(cause)
            .arguments(args)
            .sink(sink)
            .build();
    run(ctx, player, cause, interactive, command);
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
    int start = 0;
    while (start < command.length() && CLocale.isSpace(command.charAt(start))) {
      start++;
    }
    String preserved = command.substring(start);
    ctx.command().setCurrentCommand(preserved);
    String line = db.config().spaceCompress() ? compress(preserved) : preserved;

    if (!line.isEmpty()) {
      CommandEntry leadin = table.prefix(line.charAt(0));
      if (leadin != null) {
        processCmdent(ctx, leadin, null, interactive, line, line);
        return;
      }
    }

    int p = 0;
    while (p < line.length() && !CLocale.isSpace(line.charAt(p))) {
      p++;
    }
    String word = CLocale.toLower(line.substring(0, p));
    while (p < line.length() && CLocale.isSpace(line.charAt(p))) {
      p++;
    }
    String arg = line.substring(p);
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
        int a = 0;
        while (a < preserved.length() && !CLocale.isSpace(preserved.charAt(a))) {
          a++;
        }
        arg = a < preserved.length() ? preserved.substring(a + 1) : "";
      }
      processCmdent(ctx, entry, switches, interactive, arg, unparsed);
      return;
    }

    // C evaluates the line here, for the $-command matching to come; its side effects stand
    evaluate(ctx, line, true);
    Notify.notify(ctx, player, HUH_MESSAGE);
  }

  /** {@code process_command}'s space compression: runs of whitespace become one space. */
  private static String compress(String command) {
    StringBuilder out = new StringBuilder(command.length());
    int p = 0;
    int n = command.length();
    while (p < n) {
      while (p < n && !CLocale.isSpace(command.charAt(p))) {
        out.append(command.charAt(p++));
      }
      while (p < n && CLocale.isSpace(command.charAt(p))) {
        p++;
      }
      if (p < n) {
        out.append(' ');
      }
    }
    return out.toString();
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
    MushObject cause = ctx.getEnactor();
    int perms = entry.perms();
    if (((perms & CommandAccess.LOCATION) != 0 && !player.getType().hasLocation())
        || ((perms & CommandAccess.CONTENTS) != 0 && !player.getType().hasContents())
        || ((perms & CommandAccess.PLAYER) != 0 && player.getType() != ObjectType.PLAYER)) {
      Notify.notify(ctx, player, "Command incompatible with invoker type.");
      return;
    }
    if (!CommandAccess.check(db, player, perms)) {
      Notify.notify(ctx, player, NOPERM_MESSAGE);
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
        Switch sw = findSwitch(entry, name);
        if (sw == null) {
          Notify.notify(
              ctx,
              player,
              "Unrecognized switch '" + name + "' for command '" + entry.name() + "'.");
          return;
        }
        if (!CommandAccess.check(db, player, sw.perms())) {
          Notify.notify(ctx, player, NOPERM_MESSAGE);
          return;
        }
        int xkey = sw.key();
        if ((xkey & Switch.MULTIPLE) == 0) {
          if (unique) {
            Notify.notify(ctx, player, "Illegal combination of switches.");
            return;
          }
          unique = true;
        } else {
          xkey &= ~Switch.MULTIPLE;
        }
        key |= xkey;
      }
    } else if (switches != null) {
      Notify.notify(ctx, player, "Command " + entry.name() + " does not take switches.");
      return;
    }

    int interp;
    if (entry.has(CallSequence.INTERP) && (key & Switch.NOEVAL) != 0) {
      interp = ParseTo.STRIP;
      key &= ~Switch.NOEVAL;
    } else if (entry.has(CallSequence.INTERP)
        || !(interactive || entry.has(CallSequence.NOINTERP))) {
      interp = EVAL | ParseTo.STRIP;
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
        String buf1 =
            (interp & EVAL) != 0
                ? evaluate(ctx, arg, (interp & ParseTo.STRIP) != 0)
                : new ParseTo(arg, compress).next('\0', interp & ~EVAL);
        entry.handler().handle(call(ctx, key, buf1, "", List.of(), unparsed));
      }
      default -> {
        ParseTo cursor = new ParseTo(arg, compress);
        String raw1 = cursor.next('=', ParseTo.STRIP_TS);
        String rest = cursor.done() ? "" : cursor.rest();
        String buf1 = evaluate(ctx, raw1, true);
        if (entry.has(CallSequence.ARGV)) {
          List<String> args = parseArglist(ctx, rest, interp | ParseTo.STRIP_LS | ParseTo.STRIP_TS);
          entry.handler().handle(call(ctx, key, buf1, "", args, unparsed));
        } else {
          String buf2;
          if ((interp & EVAL) != 0) {
            buf2 = evaluate(ctx, rest, (interp & ParseTo.STRIP) != 0);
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

  private static Switch findSwitch(CommandEntry entry, String typed) {
    for (Switch sw : entry.switches()) {
      if (sw.matches(typed)) {
        return sw;
      }
    }
    return null;
  }

  private static CommandCall call(
      ExecutionContext ctx, int key, String arg1, String arg2, List<String> args, String unparsed) {
    return new CommandCall(
        ctx, ctx.getExecutor(), ctx.getEnactor(), key, arg1, arg2, args, unparsed);
  }

  /**
   * {@code parse_arglist(..., '\\0', eval, ...)}: the text split at top-level commas into at most
   * {@link #MAX_ARG} arguments (the last takes the rest), each evaluated if {@code eval} says so.
   */
  private List<String> parseArglist(ExecutionContext ctx, String text, int eval) {
    List<String> args = new ArrayList<>();
    boolean compress = db.config().spaceCompress();
    String whole = new ParseTo(text, compress).next('\0', 0);
    int peval = eval & ~EVAL;
    ParseTo cursor = new ParseTo(whole, compress);
    while (args.size() < MAX_ARG && !cursor.done()) {
      String piece = args.size() < MAX_ARG - 1 ? cursor.next(',', peval) : cursor.next('\0', peval);
      args.add((eval & EVAL) != 0 ? evaluate(ctx, piece, (eval & ParseTo.STRIP) != 0) : piece);
    }
    return args;
  }

  /**
   * {@code exec(..., EV_EVAL | EV_FCHECK | EV_TOP [| EV_STRIP], ...)} in the command's context, its
   * arguments included.
   */
  String evaluate(ExecutionContext ctx, String text, boolean strip) {
    EvalFlags flags = strip ? EvalFlags.DEFAULT.withStrip(true) : EvalFlags.DEFAULT;
    return parser.parse(text, flags).evaluateExpression(ctx).asString();
  }
}
