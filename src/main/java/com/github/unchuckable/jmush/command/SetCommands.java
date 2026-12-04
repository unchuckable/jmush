package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Hearing;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Matching.Target;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * {@code set.c}'s setting commands: {@code @set} (flags, attribute flags, {@code attr:value}),
 * {@code @wipe}, {@code @lock}/{@code @unlock}, {@code &attr} and the {@code @<attribute>} commands
 * {@code init_cmdtab} makes for every built-in attribute without {@code AF_NOCMD}. Not yet: the
 * other attribute commands ({@code @cpattr}, {@code @mvattr}, {@code @edit}) and {@code @power}.
 */
final class SetCommands {

  /** {@code SET_QUIET}: {@code /quiet}, no "Set." message. */
  static final int SET_QUIET = 1;

  private static final List<Switch> SET_SWITCHES = List.of(Switch.of("quiet", 1, SET_QUIET));

  /**
   * {@code indiv_attraccess_nametab}: what {@code @set obj/attr=flag} may set; the key is the
   * {@link AttributeFlag}'s ordinal.
   */
  private static final List<Switch> ATTRIBUTE_FLAG_NAMES =
      List.of(
          new Switch("hidden", 1, CommandAccess.WIZARD, AttributeFlag.MDARK.ordinal()),
          new Switch("wizard", 1, CommandAccess.WIZARD, AttributeFlag.WIZARD.ordinal()),
          Switch.of("no_command", 4, AttributeFlag.NOPROG.ordinal()),
          Switch.of("no_inherit", 4, AttributeFlag.PRIVATE.ordinal()),
          Switch.of("no_parse", 4, AttributeFlag.NOPARSE.ordinal()),
          Switch.of("visual", 1, AttributeFlag.VISUAL.ordinal()),
          Switch.of("regexp", 1, AttributeFlag.REGEXP.ordinal()),
          Switch.of("html", 2, AttributeFlag.HTML.ordinal()));

  /** {@code lock_sw}: the switch key is the index into {@link Locks#lockNames()}, plus one. */
  private static final List<Switch> LOCK_SWITCHES = lockSwitches();

  private SetCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    int build = CommandAccess.NO_SLAVE | CommandAccess.GBL_BUILD | CommandAccess.NO_GUEST;
    int function = CallSequence.INTERP | CallSequence.FUNCTION;
    return List.of(
        new CommandEntry("@set", SET_SWITCHES, build, 0, CallSequence.TWO_ARG, SetCommands::set),
        new CommandEntry(
            "@wipe", List.of(), build, 0, CallSequence.ONE_ARG | function, SetCommands::wipe),
        new CommandEntry(
            "@lock",
            LOCK_SWITCHES,
            CommandAccess.NO_SLAVE,
            0,
            CallSequence.TWO_ARG | function,
            SetCommands::lock),
        new CommandEntry(
            "@unlock",
            LOCK_SWITCHES,
            CommandAccess.NO_SLAVE,
            0,
            CallSequence.ONE_ARG | function,
            SetCommands::unlock),
        new CommandEntry(
            "&",
            List.of(),
            CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE | CommandAccess.DARK,
            0,
            CallSequence.TWO_ARG | CallSequence.LEADIN,
            SetCommands::setVariableAttribute));
  }

  /**
   * {@code init_cmdtab}'s attribute commands: {@code @<name>} (lowercase) for every built-in
   * attribute without {@code AF_NOCMD}, wizard-only for WIZARD or MDARK ones. C adds them before
   * the built-in commands, so they win a name clash.
   */
  static List<CommandEntry> attributeCommands() {
    List<CommandEntry> commands = new ArrayList<>();
    for (AttributeDefinition attribute : BuiltinAttributes.ALL) {
      if (attribute.hasFlag(AttributeFlag.NOCMD)) {
        continue;
      }
      int perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE;
      if (attribute.hasFlag(AttributeFlag.WIZARD) || attribute.hasFlag(AttributeFlag.MDARK)) {
        perms |= CommandAccess.WIZARD;
      }
      commands.add(
          new CommandEntry(
              "@" + CLocale.toLower(attribute.name()),
              List.of(),
              perms,
              0,
              CallSequence.TWO_ARG,
              call -> setAttribute(call.ctx(), attribute, call.arg1(), call.arg2())));
    }
    return commands;
  }

  private static List<Switch> lockSwitches() {
    List<Switch> switches = new ArrayList<>();
    List<Locks.LockName> names = Locks.lockNames();
    for (int i = 0; i < names.size(); i++) {
      switches.add(Switch.of(names.get(i).name(), names.get(i).minLength(), i + 1));
    }
    return List.copyOf(switches);
  }

  /** The lock attribute a {@code @lock}/{@code @unlock} key means: {@code A_LOCK} by default. */
  private static AttributeDefinition lockAttribute(int key) {
    return key == 0 ? BuiltinAttributes.LOCK : Locks.lockNames().get(key - 1).attribute();
  }

  // --- @set ---

  /**
   * {@code do_set}: {@code obj/attr=[!]attrflag}, {@code obj=attr:value} or {@code obj=[!]flag}.
   */
  private static void set(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    String name = call.arg1();
    String flag = call.arg2();
    Target target = Matching.parseAttrib(ctx, name);
    if (target != null && target.attribute() != null) {
      setAttributeFlag(call, target.thing(), target.attribute(), flag);
      return;
    }
    MushObject thing = Matching.matchControlled(ctx, name);
    if (thing == null) {
      return;
    }
    int colon = flag.indexOf(':');
    if (colon >= 0) {
      setAttributeValue(call, thing, flag.substring(0, colon), flag.substring(colon + 1));
    } else {
      setFlag(call, thing, flag);
    }
  }

  /** {@code do_set}'s {@code obj/attr=[!]flag}: an instance flag on a value the object has. */
  private static void setAttributeFlag(
      CommandCall call, MushObject thing, AttributeDefinition attribute, String flag) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    if (flag.isEmpty()) {
      Notify.notifyQuiet(ctx, player, "I don't know what you want to set!");
      return;
    }
    boolean clear = flag.charAt(0) == '!';
    String flagName = clear ? flag.substring(1) : flag;
    AttributeFlag value = searchNametab(ctx.database(), player, ATTRIBUTE_FLAG_NAMES, flagName);
    if (value == null) {
      Notify.notifyQuiet(ctx, player, "You can't set that!");
      return;
    }
    AttributeValue own = thing.getAttribute(attribute);
    if (own == null) {
      Notify.notifyQuiet(ctx, player, "Attribute not present on object.");
      return;
    }
    if (!AttributeAccess.setAttr(ctx, player, thing, attribute, own.flags())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
    flags.addAll(own.flags());
    if (clear) {
      flags.remove(value);
    } else {
      flags.add(value);
    }
    boolean couldHear = Hearing.isHearer(ctx, thing);
    setFlags(thing, attribute, flags);
    Hearing.handleEars(ctx, thing, couldHear);
    if (!quiet(call, thing)) {
      Notify.notifyQuiet(ctx, player, clear ? "Cleared." : "Set.");
    }
  }

  /**
   * {@code search_nametab}: the first entry {@code name} abbreviates; {@code null} if none does or
   * {@code player} may not use it (C's -1 and -2, which every caller treats alike).
   */
  private static AttributeFlag searchNametab(
      Database db, MushObject player, List<Switch> table, String name) {
    for (Switch entry : table) {
      if (entry.matches(name)) {
        return CommandAccess.check(db, player, entry.perms())
            ? AttributeFlag.values()[entry.key()]
            : null;
      }
    }
    return null;
  }

  /** {@code do_set}'s {@code obj=attr:value} (or {@code attr:_obj/attr}, copying a value). */
  private static void setAttributeValue(
      CommandCall call, MushObject thing, String attrName, String text) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    Optional<AttributeDefinition> created = ctx.database().attributes().getOrCreate(attrName);
    if (created.isEmpty()) {
      Notify.notifyQuiet(ctx, player, "Couldn't create attribute.");
      return;
    }
    AttributeDefinition attribute = created.get();
    AttributeValue own = thing.getAttribute(attribute);
    if (!AttributeAccess.setAttr(
        ctx, player, thing, attribute, own == null ? Set.of() : own.flags())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    String value = text;
    if (text.startsWith("_")) {
      Target source = Matching.parseAttrib(ctx, text.substring(1));
      if (source == null || source.attribute() == null) {
        Notify.notifyQuiet(ctx, player, "No match.");
        return;
      }
      // parseAttrib has checked See_attr on the inherited value
      value = source.resolved().text();
    }
    setAttributeInternal(call.ctx(), thing, attribute, value, call.key());
  }

  /**
   * {@code set_attr_internal}: writes {@code text} to {@code thing}'s {@code attribute} if the
   * executor may (checked against the flags the value has, inherited), owned by the executor's
   * owner and with those flags kept; "Set." unless quiet.
   */
  static void setAttributeInternal(
      ExecutionContext ctx, MushObject thing, AttributeDefinition attribute, String text, int key) {
    MushObject player = ctx.getExecutor();
    Resolved current = AttributeAccess.getInherited(ctx.database(), thing, attribute);
    if (!AttributeAccess.setAttr(ctx, player, thing, attribute, current.flags())) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    String value = text;
    if (attribute == BuiltinAttributes.FORWARDLIST) {
      value = checkForwardList(ctx, player, text);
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
    if ((key & SET_QUIET) == 0 && !player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Set.");
    }
  }

  /**
   * {@code fwdlist_ck}: a forward list is rewritten to the {@code #n} words naming objects the
   * setter may forward to ("{@code #n }" each, the trailing space included); every other {@code
   * #digits} word is refused with a message, and anything else is dropped. C means to refuse a list
   * that keeps nothing, but its test reads the already-rewritten (empty) text, so that just clears
   * the attribute.
   */
  private static String checkForwardList(ExecutionContext ctx, MushObject player, String text) {
    Database db = ctx.database();
    StringBuilder kept = new StringBuilder();
    int i = 0;
    while (i < text.length()) {
      int start = CLocale.skipSpace(text, i);
      int end = CLocale.skipNonSpace(text, start);
      i = end;
      if (end - start < 2
          || text.charAt(start) != '#'
          || !CLocale.isDigit(text.charAt(start + 1))) {
        continue;
      }
      int number = CNumbers.atoi(text, start + 1, end);
      MushObject target = db.get(number);
      boolean fail =
          !MushObject.isGood(target)
              || (!AttributeAccess.isGod(player)
                  && !AttributeAccess.controls(ctx, player, target)
                  && (!target.hasFlag(Flag.LINK_OK)
                      || !Locks.couldDoit(ctx, player, target, BuiltinAttributes.LLINK)));
      if (fail) {
        Notify.notify(ctx, player, "Cannot forward to #" + number + ": Permission denied.");
      } else {
        kept.append('#').append(number).append(' ');
      }
    }
    return kept.toString();
  }

  /** {@code atr_set_flags}: the value's text and owner, with new instance flags. */
  private static void setFlags(
      MushObject thing, AttributeDefinition attribute, Set<AttributeFlag> flags) {
    Resolved own = AttributeAccess.get(thing, attribute);
    thing.setAttribute(
        attribute,
        AttributeValue.builder()
            .text(own.text())
            .flags(flags)
            .setterOwner(own.owner())
            .objectOwner(thing.getOwner())
            .build());
  }

  // --- flags ---

  /** {@code flag_set}: {@code [!]flag}, by its handler's rules ({@link Flag.Setter}). */
  private static void setFlag(CommandCall call, MushObject target, String text) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    int i = CLocale.skipSpace(text, 0);
    boolean negate = i < text.length() && text.charAt(i) == '!';
    if (negate) {
      i = CLocale.skipSpace(text, i + 1);
    }
    String name = text.substring(i);
    if (name.isEmpty()) {
      Notify.notify(
          ctx,
          player,
          negate ? "You must specify a flag to clear." : "You must specify a flag to set.");
      return;
    }
    Optional<Flag> flag = ctx.database().flagByName(name);
    if (flag.isEmpty()) {
      Notify.notify(ctx, player, "I don't understand that flag.");
      return;
    }
    if (!applyFlag(ctx, target, player, flag.get(), negate)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
    } else if ((call.key() & SET_QUIET) == 0 && !player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, negate ? "Cleared." : "Set.");
    }
  }

  /** The {@code fh_*} handlers: whether {@code player} could, and if so the flag is changed. */
  private static boolean applyFlag(
      ExecutionContext ctx, MushObject target, MushObject player, Flag flag, boolean reset) {
    Database db = ctx.database();
    boolean god = AttributeAccess.isGod(player);
    boolean wizard = god || AttributeAccess.isWizard(db, player);
    boolean targetPlayer = target.getType() == ObjectType.PLAYER;
    switch (flag.setter()) {
      case ANY -> {
        return any(ctx, target, player, flag, reset);
      }
      case GOD -> {
        return god && any(ctx, target, player, flag, reset);
      }
      case WIZARD -> {
        return wizard && any(ctx, target, player, flag, reset);
      }
      case WIZ_ROYALTY -> {
        return (god || AttributeAccess.isWizRoy(db, player))
            && any(ctx, target, player, flag, reset);
      }
      case RESTRICT_PLAYER -> {
        return (!targetPlayer || wizard) && any(ctx, target, player, flag, reset);
      }
      case INHERIT -> {
        return AttributeAccess.inherits(db, player) && any(ctx, target, player, flag, reset);
      }
      case DARK -> {
        boolean hidingSelf = target == player && AttributeAccess.canHide(db, player);
        if (!reset && targetPlayer && !hidingSelf && !wizard) {
          return false;
        }
        return any(ctx, target, player, flag, reset);
      }
      case GOING -> {
        if (target.hasFlag(Flag.GOING) && reset && target.getType() != ObjectType.GARBAGE) {
          Notify.notify(ctx, player, "Your object has been spared from destruction.");
          return any(ctx, target, player, flag, reset);
        }
        return god && any(ctx, target, player, flag, reset);
      }
      case HEARING -> {
        boolean couldHear = Hearing.isHearer(ctx, target);
        any(ctx, target, player, flag, reset);
        Hearing.handleEars(ctx, target, couldHear);
        return true;
      }
      case NOT_PLAYER -> {
        return !targetPlayer && any(ctx, target, player, flag, reset);
      }
      case POWER -> {
        boolean allowed =
            flag == Flag.WATCHER
                && (AttributeAccess.isWizard(db, player)
                    || (player.getOwner().equals(target.getOwner())
                        && AttributeAccess.canWatch(db, player)));
        return allowed && any(ctx, target, player, flag, reset);
      }
      default -> throw new IllegalStateException("unknown flag setter: " + flag.setter());
    }
  }

  /** {@code fh_any}: sets or clears it -- except that God can't lose WIZARD. */
  private static boolean any(
      ExecutionContext ctx, MushObject target, MushObject player, Flag flag, boolean reset) {
    if (AttributeAccess.isGod(target) && reset && flag == Flag.WIZARD) {
      Notify.notify(ctx, player, "You cannot make God mortal.");
      return false;
    }
    if (reset) {
      target.removeFlag(flag);
    } else {
      target.addFlag(flag);
    }
    return true;
  }

  // --- &attr and @attr ---

  /** {@code do_setvattr}: {@code &attr obj=value} -- the attribute is made if it's new. */
  private static void setVariableAttribute(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    String line = call.arg1().substring(1);
    int end = CLocale.skipNonSpace(line, 0);
    String name = line.substring(0, end);
    String object = end < line.length() ? line.substring(end + 1) : "";
    Optional<AttributeDefinition> attribute = ctx.database().attributes().getOrCreate(name);
    if (attribute.isEmpty()) {
      Notify.notifyQuiet(ctx, call.player(), "That's not a good name for an attribute.");
      return;
    }
    setAttribute(ctx, attribute.get(), object, call.arg2());
  }

  /** {@code do_setattr}: {@code @attr obj=value}, the object matched noisily. */
  private static void setAttribute(
      ExecutionContext ctx, AttributeDefinition attribute, String name, String text) {
    MushObject thing = Matching.matchThing(ctx, name);
    if (thing != null) {
      setAttributeInternal(ctx, thing, attribute, text, 0);
    }
  }

  // --- @wipe ---

  /** {@code do_wipe}: clears the {@code obj[/pattern]} attributes the executor may write. */
  private static void wipe(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    String it = call.arg1();
    MushObject thing = null;
    String pattern = "*";
    if (!it.isEmpty()) {
      int slash = it.indexOf('/');
      thing = quietMatch(ctx, slash < 0 ? it : it.substring(0, slash));
      if (slash >= 0) {
        pattern = it.substring(slash + 1);
      }
    }
    if (thing == null) {
      Notify.notifyQuiet(ctx, player, "No match.");
      return;
    }
    boolean couldHear = Hearing.isHearer(ctx, thing);
    boolean gotOne = false;
    for (AttributeDefinition attribute : Matching.wildAttributes(ctx, thing, pattern)) {
      AttributeValue own = thing.getAttribute(attribute);
      Set<AttributeFlag> flags = own == null ? Set.of() : own.flags();
      if (AttributeAccess.setAttr(ctx, player, thing, attribute, flags)) {
        thing.clearAttribute(attribute);
        gotOne = true;
      }
    }
    if (!gotOne) {
      Notify.notifyQuiet(ctx, player, "No matching attributes.");
    } else {
      Hearing.handleEars(ctx, thing, couldHear);
      if (!player.hasFlag(Flag.QUIET)) {
        Notify.notifyQuiet(ctx, player, "Wiped.");
      }
    }
  }

  /** {@code match_everything(MAT_EXIT_PARENTS)} without messages: the object, or {@code null}. */
  private static MushObject quietMatch(ExecutionContext ctx, String name) {
    ObjectMatching md = ObjectMatching.init(ctx, ctx.getExecutor(), name, null);
    md.matchEverything(ObjectMatching.EXIT_PARENTS);
    return md.result();
  }

  // --- @lock / @unlock ---

  /** {@code do_lock}: {@code obj=key} (a lock), or {@code obj/attr} (locks the value). */
  private static void lock(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    Target target = Matching.parseAttrib(ctx, call.arg1());
    if (target != null && target.attribute() != null) {
      lockAttribute(call, target, true);
      return;
    }
    ObjectMatching md = ObjectMatching.init(ctx, player, call.arg1(), null);
    md.matchEverything(ObjectMatching.EXIT_PARENTS);
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notifyQuiet(
          ctx,
          player,
          md.isAmbiguous()
              ? "I don't know which one you want to lock!"
              : "I don't see what you want to lock!");
      return;
    }
    if (!AttributeAccess.controls(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, "You can't lock that!");
      return;
    }
    String keyText = call.arg2();
    for (int i = 0; i < keyText.length(); i++) {
      char c = keyText.charAt(i);
      if (c == '\t' || c == '\r' || c == '\n' || c == 27) {
        Notify.notifyQuiet(ctx, player, "That is not a valid lock.");
        return;
      }
    }
    Boolexp key = Boolexp.parse(ctx, player, keyText, false, m -> Notify.notify(ctx, player, m));
    if (key == null) {
      Notify.notifyQuiet(ctx, player, "I don't understand that key.");
      return;
    }
    thing.setAttribute(
        lockAttribute(call.key()), AttributeValue.of(Boolexp.unparseStored(ctx.database(), key)));
    if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Locked.");
    }
  }

  /** {@code do_unlock}: clears {@code obj}'s lock, or unlocks the value {@code obj/attr}. */
  private static void unlock(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    Target target = Matching.parseAttrib(ctx, call.arg1());
    if (target != null && target.attribute() != null) {
      lockAttribute(call, target, false);
      return;
    }
    MushObject thing = Matching.matchControlled(ctx, call.arg1());
    if (thing != null) {
      thing.clearAttribute(lockAttribute(call.key()));
      if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
        Notify.notifyQuiet(ctx, player, "Unlocked.");
      }
    }
  }

  /**
   * {@code do_lock}/{@code do_unlock} on {@code obj/attr}: sets or clears the value's LOCK flag.
   * God may; otherwise not on God, and only one who could write that attribute on themselves and
   * owns the value or is a wizard.
   */
  private static void lockAttribute(CommandCall call, Target target, boolean lock) {
    ExecutionContext ctx = call.ctx();
    MushObject player = call.player();
    MushObject thing = target.thing();
    AttributeDefinition attribute = target.attribute();
    AttributeValue own = thing.getAttribute(attribute);
    if (own == null) {
      Notify.notifyQuiet(ctx, player, "Attribute not present on object.");
      return;
    }
    Database db = ctx.database();
    Resolved resolved = AttributeAccess.get(thing, attribute);
    boolean allowed =
        AttributeAccess.isGod(player)
            || (!AttributeAccess.isGod(thing)
                && AttributeAccess.setAttr(ctx, player, player, attribute, Set.of())
                && (AttributeAccess.isWizard(db, player)
                    || resolved.owner().equals(player.getOwner())));
    if (!allowed) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
    flags.addAll(own.flags());
    if (lock) {
      flags.add(AttributeFlag.LOCK);
    } else {
      flags.remove(AttributeFlag.LOCK);
    }
    setFlags(thing, attribute, flags);
    // do_unlock's owner test is C's Owner(player != Owner(thing)), always true
    if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, lock ? "Attribute locked." : "Attribute unlocked.");
    }
  }

  private static boolean quiet(CommandCall call, MushObject thing) {
    return (call.key() & SET_QUIET) != 0
        || call.player().hasFlag(Flag.QUIET)
        || thing.hasFlag(Flag.QUIET);
  }
}
