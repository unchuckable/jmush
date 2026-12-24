package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Hearing;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * {@code funceval.c}'s side-effect functions: {@code link}, {@code tel}, {@code wipe}, {@code
 * pemit}, {@code remit}, {@code force}, {@code trigger}, {@code wait}, {@code command}, {@code
 * create} and {@code set} -- commands as functions, run by the executor with the enactor as cause.
 * They live with the commands whose bodies they call; {@link BuiltinCommands#functionProviders()}
 * hands them to the function registry.
 *
 * <p>{@code check_command}'s permission test is not {@code process_cmdent}'s: the invoker's type,
 * the command's permissions and the building switch, but not the interpret switch, no switches and
 * no hooks. It looks the command up by its current name, so an {@code @addcommand} over it decides
 * the permissions (none), while the built-in body still runs, as in C.
 */
public final class SideEffectFunctions {

  private static final Value EMPTY = Value.of("");
  private static final Value NOPERM = Value.of(MushErrors.PERMISSION_DENIED);
  private static final Value NOTHING = Value.of("#-1");

  private SideEffectFunctions() {
    // function provider, do not instantiate
  }

  private static CommandTable table(Database db) {
    CommandProcessor processor = CommandProcessor.find(db);
    return processor == null ? null : processor.table();
  }

  /** {@code Invalid_Objtype}, {@code check_access} and the building switch for {@code entry}. */
  private static boolean mayUse(ExecutionContext ctx, MushObject player, CommandEntry entry) {
    Database db = ctx.database();
    int perms = entry.perms();
    return !CommandAccess.invalidObjectType(player, perms)
        && CommandAccess.check(db, player, perms)
        && !CommandAccess.buildingRefused(db, player, perms);
  }

  /** {@code check_command}: whether the executor may not use the command {@code name}. */
  private static boolean refused(ExecutionContext ctx, String name) {
    CommandTable table = table(ctx.database());
    CommandEntry entry = table == null ? null : table.lookup(name);
    return entry != null && !mayUse(ctx, ctx.getExecutor(), entry);
  }

  /** {@code link(obj, dest)}: {@code @link}. */
  @MushFunction(name = "link")
  public static Value link(ExecutionContext ctx, Value what, Value where) {
    if (refused(ctx, "@link")) {
      return ctx.command().refuse(NOPERM);
    }
    BuildCommands.link(ctx, ctx.getExecutor(), what.asString(), where.asString());
    return EMPTY;
  }

  /** {@code tel(obj, dest)}: {@code @teleport}, no switches. */
  @MushFunction(name = "tel")
  public static Value tel(ExecutionContext ctx, Value what, Value where) {
    if (refused(ctx, "@teleport")) {
      return ctx.command().refuse(NOPERM);
    }
    MoveCommands.teleport(
        ctx, ctx.getExecutor(), ctx.database(), 0, what.asString(), where.asString());
    return EMPTY;
  }

  /**
   * {@code program(player, obj/attr[:message])} with {@code PROGRAM_FUNCTION}: {@code @program}
   * with the executor as programmer, returning nothing. Guess: refused like the vanilla side-effect
   * functions, and the message works as the command's.
   */
  @MushFunction(name = "program", patch = ProductionPatch.PROGRAM_FUNCTION)
  public static Value program(ExecutionContext ctx, Value player, Value command) {
    if (refused(ctx, "@program")) {
      return ctx.command().refuse(NOPERM);
    }
    ProgramCommands.program(
        ctx, ctx.getExecutor(), ctx.database(), player.asString(), command.asString());
    return EMPTY;
  }

  /** {@code wipe(obj[/pattern])}: {@code @wipe}. */
  @MushFunction(name = "wipe")
  public static Value wipe(ExecutionContext ctx, Value what) {
    if (refused(ctx, "@wipe")) {
      return ctx.command().refuse(NOPERM);
    }
    SetCommands.wipe(ctx, ctx.getExecutor(), what.asString());
    return EMPTY;
  }

  /** {@code pemit(list, message)}: {@code do_pemit_list} -- {@code @pemit/list}. */
  @MushFunction(name = "pemit")
  public static Value pemit(ExecutionContext ctx, Value list, Value message) {
    if (refused(ctx, "@pemit")) {
      return ctx.command().refuse(NOPERM);
    }
    SpeechCommands.pemitList(ctx, ctx.getExecutor(), list.asString(), message.asString(), false);
    return EMPTY;
  }

  /** {@code remit(list, message)}: {@code do_pemit_list} to each one's contents. */
  @MushFunction(name = "remit")
  public static Value remit(ExecutionContext ctx, Value list, Value message) {
    if (refused(ctx, "@pemit")) {
      return ctx.command().refuse(NOPERM);
    }
    SpeechCommands.pemitList(ctx, ctx.getExecutor(), list.asString(), message.asString(), true);
    return EMPTY;
  }

  /** {@code force(obj, command)}: {@code @force}, with the evaluation's {@code %0}-{@code %9}. */
  @MushFunction(name = "force")
  public static Value force(ExecutionContext ctx, Value what, Value command) {
    if (refused(ctx, "@force")) {
      return ctx.command().refuse(NOPERM);
    }
    ControlCommands.force(ctx, ctx.getExecutor(), what.asString(), command.asString());
    return EMPTY;
  }

  /** {@code trigger(obj/attr[, args...])}: {@code @trigger}. */
  @MushFunction(
      name = "trigger",
      minArgs = 1,
      arityMessage = MushFunction.ArityMessage.TOO_FEW_ARGUMENTS)
  public static Value trigger(ExecutionContext ctx, List<Value> args) {
    if (refused(ctx, "@trigger")) {
      return ctx.command().refuse(NOPERM);
    }
    List<String> rest = new ArrayList<>(args.size() - 1);
    for (int i = 1; i < args.size(); i++) {
      rest.add(args.get(i).asString());
    }
    QueueCommands.trigger(ctx, ctx.getExecutor(), 0, args.get(0).asString(), rest);
    return EMPTY;
  }

  /** {@code wait(event, commands)}: {@code @wait} -- with no permission check at all, as in C. */
  @MushFunction(name = "wait")
  public static Value wait(ExecutionContext ctx, Value event, Value command) {
    QueueCommands.waitCommand(
        ctx, ctx.getExecutor(), ctx.database(), event.asString(), command.asString());
    return EMPTY;
  }

  /**
   * {@code command(name[, arg1[, arg2]])}: a built-in marked {@code CS_FUNCTION}, by its exact
   * table name, with its table key (switches' bits gone) and the arguments as given; failures are
   * told, not returned.
   */
  @MushFunction(name = "command")
  public static Value command(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      return EMPTY;
    }
    MushObject player = ctx.getExecutor();
    CommandTable table = table(ctx.database());
    CommandEntry entry = table == null ? null : table.lookup(args.get(0).asString());
    if (entry == null) {
      Notify.notify(ctx, player, "Command not found.");
      return EMPTY;
    }
    if (!mayUse(ctx, player, entry)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return EMPTY;
    }
    if (!entry.has(CallSequence.FUNCTION) || entry.has(CallSequence.ADDED)) {
      Notify.notify(ctx, player, "Cannot call that command.");
      return EMPTY;
    }
    int key = entry.key() & ~(Switch.GOT_UNIQUE | Switch.MULTIPLE | Switch.NOEVAL);
    String arg1 = args.size() > 1 ? args.get(1).asString() : "";
    String arg2 = args.size() > 2 ? args.get(2).asString() : "";
    switch (entry.callSequence() & CallSequence.NARG_MASK) {
      case CallSequence.NO_ARGS ->
          entry.handler().handle(new CommandCall(ctx, key, "", "", List.of(), ""));
      case CallSequence.ONE_ARG ->
          entry.handler().handle(new CommandCall(ctx, key, arg1, "", List.of(), ""));
      case CallSequence.TWO_ARG ->
          entry.handler().handle(new CommandCall(ctx, key, arg1, arg2, List.of(), ""));
      default -> Notify.notify(ctx, player, "Invalid command handler.");
    }
    return EMPTY;
  }

  /**
   * {@code create(name, cost[, type])}: a thing (in the creator's inventory, homed by {@code
   * new_home}; {@code cost} within {@code create_min_cost}..{@code create_max_cost}, empty for the
   * minimum), a room ({@code r}) or an unlinked exit ({@code e}, in the creator's exit list); its
   * dbref, or {@code #-1} if {@code create_obj} refused (and said why).
   */
  @MushFunction(name = "create", returns = ResultKind.DBREF, minArgs = 2, maxArgs = 3)
  public static Value create(ExecutionContext ctx, List<Value> args) {
    char type = 't';
    if (args.size() >= 3) {
      String sep = args.get(2).asString();
      if (sep.length() > 1) {
        throw new MushValueException(MushErrors.SEPARATOR_MUST_BE_ONE_CHARACTER);
      }
      if (!sep.isEmpty()) {
        type = sep.charAt(0);
      }
    }
    String name = args.get(0).asString();
    if (name.isEmpty()) {
      return Value.of("#-1 ILLEGAL NAME");
    }
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    MushObject thing;
    switch (type) {
      case 'r' -> {
        if (refused(ctx, "@dig")) {
          return ctx.command().refuse(NOPERM);
        }
        thing = BuildCommands.createObject(ctx, player, ObjectType.ROOM, name, 0);
      }
      case 'e' -> {
        if (refused(ctx, "@open")) {
          return ctx.command().refuse(NOPERM);
        }
        thing = BuildCommands.createObject(ctx, player, ObjectType.EXIT, name, 0);
        if (thing != null) {
          Locations.addExit(player, thing);
        }
      }
      default -> {
        if (refused(ctx, "@create")) {
          return ctx.command().refuse(NOPERM);
        }
        int cost = db.config().createMinCost();
        String costText = args.get(1).asString();
        if (!costText.isEmpty()) {
          cost = CNumbers.atoi(costText);
          if (cost < db.config().createMinCost() || cost > db.config().createMaxCost()) {
            return Value.of("#-1 COST OUT OF RANGE");
          }
        }
        thing = BuildCommands.createObject(ctx, player, ObjectType.THING, name, cost);
        if (thing != null) {
          Movement.viaGeneric(ctx, thing, player.getDbRef(), null, 0);
          thing.setLink(BuildCommands.newHome(ctx, player));
        }
      }
    }
    return thing == null ? NOTHING : Value.ofDbRef(thing.getDbRef());
  }

  /**
   * {@code set(obj/attr, [!]attrflag)}, {@code set(obj, attr:value)} (or {@code attr:_obj/attr})
   * and {@code set(obj, [!]flag)}: {@code fun_set}, which returns its own errors where {@code @set}
   * would tell them -- and keeps C's slips: an empty attribute flag answers two errors, a flag is
   * set silently, and copying reads the source object's value of the named source attribute but
   * checks it against the destination attribute's definition (an unknown source copies {@code ""}).
   */
  @MushFunction(name = "set")
  public static Value set(ExecutionContext ctx, Value objectText, Value flagText) {
    if (refused(ctx, "@set")) {
      return ctx.command().refuse(NOPERM);
    }
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    String spec = objectText.asString();
    String flag = flagText.asString();
    Matching.Target target = Matching.parseAttrib(ctx, spec);
    if (target != null && target.attribute() != null) {
      String prefix = flag.isEmpty() ? "#-1 UNSPECIFIED PARAMETER" : "";
      boolean clear = !flag.isEmpty() && flag.charAt(0) == '!';
      AttributeFlag value =
          SetCommands.searchNametab(
              db, player, SetCommands.ATTRIBUTE_FLAG_NAMES, clear ? flag.substring(1) : flag);
      if (value == null) {
        return Value.of(prefix + "#-1 CAN NOT SET");
      }
      MushObject thing = target.thing();
      AttributeValue own = thing.getAttribute(target.attribute());
      if (own == null) {
        return Value.of(prefix + "#-1 ATTRIBUTE NOT PRESENT ON OBJECT");
      }
      if (!AttributeAccess.setAttr(ctx, player, thing, target.attribute(), own.flags())) {
        return ctx.command().refuse(Value.of(prefix + MushErrors.PERMISSION_DENIED));
      }
      Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
      flags.addAll(own.flags());
      if (clear) {
        flags.remove(value);
      } else {
        flags.add(value);
      }
      SetCommands.setFlags(thing, target.attribute(), flags);
      return Value.of(prefix);
    }
    MushObject thing = Matching.matchControlled(ctx, spec);
    if (thing == null) {
      return ctx.command().refuse(NOTHING);
    }
    int colon = flag.indexOf(':');
    if (colon < 0) {
      SetCommands.setFlag(ctx, 0, thing, flag);
      return EMPTY;
    }
    return writeAttribute(ctx, thing, flag.substring(0, colon), flag.substring(colon + 1), true);
  }

  /**
   * {@code set(object, attribute:text)} with the parts apart and the text taken literally (a
   * leading {@code _} doesn't copy another attribute), for a module: the same checks; {@code ""} or
   * why not. The caller answers for {@code function_access} on {@code set}.
   */
  public static Value setLiteral(
      ExecutionContext ctx, String object, String attribute, String text) {
    if (refused(ctx, "@set")) {
      return ctx.command().refuse(NOPERM);
    }
    MushObject thing = Matching.matchControlled(ctx, object);
    if (thing == null) {
      return ctx.command().refuse(NOTHING);
    }
    return writeAttribute(ctx, thing, attribute, text, false);
  }

  private static Value writeAttribute(
      ExecutionContext ctx, MushObject thing, String name, String text, boolean mayCopy) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    Optional<AttributeDefinition> created = db.attributes().getOrCreate(name);
    if (created.isEmpty()) {
      return Value.of("#-1 UNABLE TO CREATE ATTRIBUTE");
    }
    AttributeDefinition attribute = created.get();
    AttributeValue own = thing.getAttribute(attribute);
    if (!AttributeAccess.setAttr(
        ctx, player, thing, attribute, own == null ? Set.of() : own.flags())) {
      return ctx.command().refuse(NOPERM);
    }
    if (mayCopy && text.startsWith("_")) {
      Matching.Target source = Matching.parseAttrib(ctx, text.substring(1));
      if (source == null) {
        return Value.of(MushErrors.NO_MATCH);
      }
      Resolved resolved =
          source.attribute() == null
              ? new Resolved("", source.thing().getOwner(), Set.of())
              : source.resolved();
      if (!AttributeAccess.seeAttr(
          ctx, player, source.thing(), attribute, resolved.owner(), resolved.flags())) {
        return ctx.command().refuse(NOPERM);
      }
      text = resolved.text();
    }
    return setAttributeInternal(ctx, thing, attribute, text);
  }

  /** {@code fun_set}'s {@code set_attr_internal}: {@code @set}'s, failing with C's text. */
  private static Value setAttributeInternal(
      ExecutionContext ctx, MushObject thing, AttributeDefinition attribute, String text) {
    MushObject player = ctx.getExecutor();
    Resolved current = AttributeAccess.getInherited(ctx.database(), thing, attribute);
    if (!AttributeAccess.setAttr(ctx, player, thing, attribute, current.flags())) {
      return ctx.command().refuse(Value.of("#-1 PERMISSION DENIED."));
    }
    if (SetCommands.overwritesScript(thing, attribute, text)) {
      return Value.of("#-1 THAT IS A SCRIPT");
    }
    String value = text;
    if (attribute == BuiltinAttributes.FORWARDLIST) {
      value = SetCommands.checkForwardList(ctx, player, text);
    }
    boolean couldHear = Hearing.isHearer(ctx, thing);
    thing.setAttribute(
        attribute,
        AttributeValue.builder()
            .text(value)
            .flags(current.flags())
            .setterOwner(player.getOwner())
            .objectOwner(thing.getOwner())
            .build());
    Hearing.handleEars(ctx, thing, couldHear);
    if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Set.");
    }
    return EMPTY;
  }
}
