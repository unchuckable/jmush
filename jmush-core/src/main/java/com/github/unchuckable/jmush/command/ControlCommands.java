package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import com.github.unchuckable.jmush.mushcode.Verbs;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.UserFunction;
import java.util.ArrayList;
import java.util.List;

/**
 * Commands that run other commands: {@code @force} and its {@code #} lead-in ({@code wiz.c}),
 * {@code @dolist} ({@code walkdb.c}), {@code @switch}, {@code @verb} and {@code @eval} ({@code
 * predicates.c}), and {@code @function} ({@code functions.c}), which makes an attribute a global
 * softcode function ({@link UserFunction}).
 *
 * <p>Like C's, the command lists are queued ({@link Queue#waitQue}), not run at once: with the
 * command's {@code %0}-{@code %9} and its {@code %q} registers as they are when queued.
 */
final class ControlCommands {

  private static final int DOLIST_DELIMIT = 1;
  private static final int DOLIST_NOTIFY = 2;

  private static final int SWITCH_DEFAULT = 0;
  private static final int SWITCH_ANY = 1;
  private static final int SWITCH_ONE = 2;

  /** {@code EV_FCHECK | EV_EVAL | EV_TOP}: how {@code @switch} evaluates its cases. */
  private static final EvalFlags CASE_FLAGS = EvalFlags.DEFAULT;

  private ControlCommands() {
    // static helpers, do not instantiate
  }

  /** The command's own arguments ({@code CS_CMDARG}'s {@code cargs}), for queued commands. */
  private static List<String> commandArgs(ExecutionContext ctx) {
    List<String> cargs = new ArrayList<>(ctx.argumentCount());
    for (int i = 0; i < ctx.argumentCount(); i++) {
      cargs.add(ctx.getArgument(i).asString());
    }
    return cargs;
  }

  /** {@code wait_que(player, cause, 0, NOTHING, 0, command, cargs, global_regs)}. */
  static void queue(ExecutionContext ctx, MushObject player, MushObject cause, String command) {
    Queue.waitQue(
        ctx,
        player,
        cause,
        0,
        null,
        null,
        command,
        commandArgs(ctx),
        ctx.command().registerTexts());
  }

  // --- @force, # ---

  /** {@code do_force}: queues {@code command} for an object the player controls, as its cause. */
  @MushCommand(
      name = "@force",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_INTERP | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.CMDARG)
  static void force(ExecutionContext ctx, MushObject player, String what, String command) {
    MushObject victim = Matching.matchControlled(ctx, what);
    if (victim == null) {
      return;
    }
    queue(ctx, victim, player, command);
  }

  /**
   * {@code do_force_prefixed}: {@code #<obj> <command>} -- the whole line evaluated, then split at
   * its first space into {@link #force}'s two arguments; nothing happens without a command.
   */
  @MushCommand(
      name = "#",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_INTERP | CommandAccess.DARK,
      callSequence =
          CallSequence.ONE_ARG | CallSequence.INTERP | CallSequence.CMDARG | CallSequence.LEADIN)
  static void forcePrefixed(ExecutionContext ctx, MushObject player, Database db, String line) {
    ParseTo cursor = new ParseTo(line, db.config().spaceCompress());
    String what = cursor.next(' ', 0);
    if (cursor.done()) {
      return;
    }
    String command = CLocale.stripLeading(cursor.rest());
    if (!command.isEmpty()) {
      force(ctx, player, what, command);
    }
  }

  // --- @dolist ---

  /**
   * {@code do_dolist}: queues {@code command} once per list element, with {@code ##} replaced by
   * the element and then {@code #@} by its position; {@code /delimit} takes the separator as the
   * list's first word, {@code /notify} queues an {@code @notify me} after them.
   */
  @MushCommand(
      name = "@dolist",
      perms = CommandAccess.GBL_INTERP,
      callSequence =
          CallSequence.TWO_ARG
              | CallSequence.CMDARG
              | CallSequence.NOINTERP
              | CallSequence.STRIP_AROUND,
      switches = {
        @CommandSwitch(name = "delimit", minLength = 1, key = DOLIST_DELIMIT),
        @CommandSwitch(name = "space", minLength = 1, key = 0),
        @CommandSwitch(name = "notify", minLength = 1, key = DOLIST_NOTIFY, multiple = true)
      })
  static void dolist(
      ExecutionContext ctx, MushObject player, Database db, int key, String list, String command) {
    if (list.isEmpty()) {
      Notify.notify(ctx, player, "That's terrific, but what should I do with the list?");
      return;
    }
    ParseTo cursor = new ParseTo(list, db.config().spaceCompress());
    char delimiter = ' ';
    if ((key & DOLIST_DELIMIT) != 0) {
      String given = cursor.next(' ', ParseTo.STRIP);
      if (given.length() > 1) {
        Notify.notify(ctx, player, "The delimiter must be a single character!");
        return;
      }
      delimiter = given.isEmpty() ? '\0' : given.charAt(0);
    }
    MushObject cause = ctx.getEnactor();
    int number = 0;
    while (!cursor.done()) {
      while (cursor.skip(delimiter)) {
        // C: while (*curr == delimiter) curr++;
      }
      String rest = cursor.rest();
      if (rest.isEmpty()) {
        break;
      }
      number++;
      String element = cursor.next(delimiter, ParseTo.STRIP);
      String bound = StringUtils.replaceString("##", element, command);
      queue(ctx, player, cause, StringUtils.replaceString("#@", Integer.toString(number), bound));
    }
    if ((key & DOLIST_NOTIFY) != 0) {
      Queue.waitQue(
          ctx,
          player,
          cause,
          0,
          null,
          BuiltinAttributes.SEMAPHORE,
          "@notify me",
          commandArgs(ctx),
          ctx.command().registerTexts());
    }
  }

  // --- @switch ---

  /**
   * {@code do_switch}: {@code @switch <value>=<case>,<commands>,...[,<default>]} -- each case is
   * evaluated and wildcard-matched ({@code wild_match}: {@code >}/{@code <} compare) against the
   * value; a match queues its commands with {@code #$} replaced by the value. {@code /first} stops
   * at the first match, {@code /all} doesn't; neither means {@code switch_default_all}. The default
   * runs only if nothing matched.
   */
  @MushCommand(
      name = "@switch",
      perms = CommandAccess.GBL_INTERP,
      callSequence =
          CallSequence.TWO_ARG
              | CallSequence.ARGV
              | CallSequence.CMDARG
              | CallSequence.NOINTERP
              | CallSequence.STRIP_AROUND,
      switches = {
        @CommandSwitch(name = "all", minLength = 1, key = SWITCH_ANY),
        @CommandSwitch(name = "default", minLength = 1, key = SWITCH_DEFAULT),
        @CommandSwitch(name = "first", minLength = 1, key = SWITCH_ONE)
      })
  static void switchCommand(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String expr,
      List<String> args) {
    int nargs = args.size();
    if (nargs <= 0) {
      return;
    }
    if (key == SWITCH_DEFAULT) {
      key = db.config().switchDefaultAll() ? SWITCH_ANY : SWITCH_ONE;
    }
    MushObject cause = ctx.getEnactor();
    boolean any = false;
    int a;
    for (a = 0; a < nargs - 1; a += 2) {
      String pattern = Lbuf.cap(CommandProcessor.evaluate(ctx, args.get(a), CASE_FLAGS));
      if (Locks.wildMatch(pattern, expr)) {
        queue(ctx, player, cause, StringUtils.replaceString("#$", expr, args.get(a + 1)));
        if (key == SWITCH_ONE) {
          return;
        }
        any = true;
      }
    }
    if (a < nargs && !any) {
      queue(ctx, player, cause, StringUtils.replaceString("#$", expr, args.get(a)));
    }
  }

  // --- @verb ---

  /**
   * {@code do_verb}: {@code @verb <victim>=<actor>,<what>,<whatd>,<owhat>,<owhatd>,<awhat>,<args>}
   * -- {@code did_it} for {@code actor} (default: the enactor) on {@code victim}: the victim's
   * {@code what} message (else {@code whatd}) to the actor, {@code owhat} (else {@code owhatd}) to
   * the actor's neighbors, then {@code awhat} queued, with {@code args} (comma-separated) as {@code
   * %0}-{@code %9}. The player must control the actor; without control of the victim too, there's
   * no action, and messages the player couldn't read are replaced by their defaults.
   */
  @MushCommand(
      name = "@verb",
      perms = CommandAccess.GBL_INTERP | CommandAccess.NO_SLAVE,
      callSequence =
          CallSequence.TWO_ARG
              | CallSequence.ARGV
              | CallSequence.INTERP
              | CallSequence.STRIP_AROUND)
  static void verb(
      ExecutionContext ctx, MushObject player, Database db, String victimName, List<String> args) {
    if (victimName.isEmpty()) {
      Notify.notify(ctx, player, "Nothing to do.");
      return;
    }
    MushObject victim = Matching.matchThing(ctx, victimName);
    if (!MushObject.isGood(victim)) {
      return;
    }
    int nargs = args.size();
    MushObject actor;
    if (nargs >= 1 && !args.get(0).isEmpty()) {
      actor = Matching.matchThing(ctx, args.get(0));
      if (!MushObject.isGood(actor)) {
        return;
      }
    } else {
      actor = ctx.getEnactor();
    }
    if (!AttributeAccess.controls(ctx, player, actor)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    boolean restricted = !AttributeAccess.controls(ctx, player, victim);
    AttributeDefinition what = nargs >= 2 ? db.attributes().lookup(args.get(1)) : null;
    String whatDefault = nargs >= 3 && !args.get(2).isEmpty() ? args.get(2) : null;
    AttributeDefinition owhat = nargs >= 4 ? db.attributes().lookup(args.get(3)) : null;
    String owhatDefault = nargs >= 5 && !args.get(4).isEmpty() ? args.get(4) : null;
    AttributeDefinition awhat = nargs >= 6 ? db.attributes().lookup(args.get(5)) : null;
    List<String> xargs = nargs >= 7 ? splitArgs(args.get(6), db) : List.of();
    what = readable(ctx, player, victim, what, restricted);
    owhat = readable(ctx, player, victim, owhat, restricted);
    if (restricted) {
      awhat = null;
    }
    Verbs.performVerb(ctx, actor, victim, what, whatDefault, owhat, owhatDefault, awhat, xargs);
  }

  /**
   * {@code @verb}'s read check: {@code attribute} if {@code player} may read it on {@code victim}
   * ({@code Read_attr}, and for a remote {@code Desc} without control nearness or examining), else
   * {@code null}.
   */
  private static AttributeDefinition readable(
      ExecutionContext ctx,
      MushObject player,
      MushObject victim,
      AttributeDefinition attribute,
      boolean restricted) {
    if (attribute == null) {
      return null;
    }
    Database db = ctx.database();
    var info = AttributeAccess.get(victim, attribute);
    if (!AttributeAccess.readAttr(ctx, player, victim, attribute, info.owner(), info.flags())
        || (restricted
            && attribute == BuiltinAttributes.DESC
            && !db.config().readRemoteDesc()
            && !AttributeAccess.examinable(ctx, player, victim)
            && !Locations.nearby(player, victim))) {
      return null;
    }
    return attribute;
  }

  /**
   * {@code parse_arglist(..., text, '\\0', EV_STRIP_LS | EV_STRIP_TS, xargs, 10)}: {@code text}
   * split at top-level commas into at most ten arguments, the last taking the rest.
   */
  private static List<String> splitArgs(String text, Database db) {
    boolean compress = db.config().spaceCompress();
    ParseTo cursor = new ParseTo(new ParseTo(text, compress).next('\0', 0), compress);
    List<String> xargs = new ArrayList<>();
    int eval = ParseTo.STRIP_LS | ParseTo.STRIP_TS;
    while (xargs.size() < 10 && !cursor.done()) {
      xargs.add(xargs.size() < 9 ? cursor.next(',', eval) : cursor.next('\0', eval));
    }
    return xargs;
  }

  // --- @eval ---

  /** {@code do_eval}: nothing -- its argument is evaluated for its side effects. */
  @MushCommand(
      name = "@eval",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  static void eval(ExecutionContext ctx) {
    // the argument has been evaluated: that's all
  }

  // --- @function ---

  /**
   * {@code do_function}: {@code @function <name>=<obj>/<attr>} makes the attribute a global
   * function ({@link UserFunction}), or redefines one; a built-in's name can't be taken. {@code
   * /noeval} passes its arguments unevaluated, {@code /privileged} runs it as the object (which the
   * definer must control), {@code /preserve} restores the {@code %q} registers after it.
   */
  @MushCommand(
      name = "@function",
      perms = CommandAccess.GOD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "noeval",
            minLength = 1,
            key = UserFunction.NO_EVAL,
            perms = CommandAccess.WIZARD,
            multiple = true),
        @CommandSwitch(
            name = "privileged",
            minLength = 3,
            key = UserFunction.PRIVILEGED,
            perms = CommandAccess.WIZARD,
            multiple = true),
        @CommandSwitch(
            name = "preserve",
            minLength = 3,
            key = UserFunction.PRESERVE,
            perms = CommandAccess.WIZARD,
            multiple = true)
      })
  static void function(
      ExecutionContext ctx, MushObject player, int key, String fname, String target) {
    // C copies the name into an SBUF and lowercases it
    String name =
        CLocale.toLower(
            fname.length() >= Lbuf.SBUF_SIZE ? fname.substring(0, Lbuf.SBUF_SIZE - 1) : fname);
    FunctionRegistry functions = ctx.parser().functions();
    if (functions.isBuiltin(name)) {
      Notify.notifyQuiet(ctx, player, "Function already defined in builtin function table.");
      return;
    }
    Matching.Target found = Matching.parseAttrib(ctx, target);
    if (found == null) {
      Notify.notifyQuiet(ctx, player, Matching.NOMATCH_MESSAGE);
      return;
    }
    if (found.attribute() == null) {
      Notify.notifyQuiet(ctx, player, "No such attribute.");
      return;
    }
    if ((key & UserFunction.PRIVILEGED) != 0
        && !AttributeAccess.controls(ctx, player, found.thing())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    UserFunction previous = functions.userFunction(name);
    functions.define(
        new UserFunction(
            previous != null ? previous.name() : CLocale.toUpper(name),
            found.thing().getDbRef(),
            found.attribute(),
            key));
    // texts parsed before may have read the name as plain text
    ctx.parser().clearCache();
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Function " + fname + " defined.");
    }
  }

  /** {@code do_comment}: {@code @@} does nothing -- a comment. */
  @MushCommand(name = "@@", perms = CommandAccess.PUBLIC, callSequence = CallSequence.NO_ARGS)
  static void comment() {
    // nothing at all
  }
}
