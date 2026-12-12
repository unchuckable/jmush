package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Map;

/**
 * {@code predicates.c}'s command-table commands: {@code @addcommand}, {@code @delcommand} and
 * {@code @listcommands} ({@code $}-command attributes run as built-in commands, see {@link
 * AddedCommand}) and {@code @hook} (attributes evaluated around a built-in, see {@link
 * CommandHooks}). They change the live table ({@link CommandProcessor#table()}); nothing of it is
 * saved, as in C.
 */
public final class TableCommands {

  static final int HOOK_BEFORE = 1;
  static final int HOOK_AFTER = 2;
  static final int HOOK_PRESERVE = 4;
  static final int HOOK_NOPRESERVE = 8;

  private TableCommands() {
    // command provider, do not instantiate
  }

  private static CommandTable table(Database db) {
    CommandProcessor processor = db.extension(CommandProcessor.class);
    return processor == null ? null : processor.table();
  }

  /**
   * The object and attribute {@code spec} names ({@code parse_attrib}), or null if the object
   * doesn't match or the attribute isn't there or can't be seen (C's {@code NOTHING}).
   */
  private static AddedCommand.Source source(ExecutionContext ctx, String spec) {
    Matching.Target target = Matching.parseAttrib(ctx, spec);
    if (target == null || target.attribute() == null) {
      return null;
    }
    return new AddedCommand.Source(target.thing().getDbRef(), target.attribute());
  }

  /** {@code do_addcommand}: {@code @addcommand <name>=<obj>/<attr>}. */
  @MushCommand(name = "@addcommand", perms = CommandAccess.GOD, callSequence = CallSequence.TWO_ARG)
  static void addCommand(ExecutionContext ctx, MushObject player, String name, String command) {
    CommandTable table = table(ctx.database());
    if (name.isEmpty() || name.startsWith("__") || table == null) {
      Notify.notify(ctx, player, "Sorry.");
      return;
    }
    AddedCommand.Source source = source(ctx, command);
    if (source == null) {
      Notify.notify(ctx, player, "No such attribute.");
      return;
    }
    Notify.notify(ctx, player, table.addCommand(CLocale.toLower(name), source));
  }

  /** {@code do_delcommand}: {@code @delcommand <name>[=<obj>/<attr>]}. */
  @MushCommand(name = "@delcommand", perms = CommandAccess.GOD, callSequence = CallSequence.TWO_ARG)
  static void delCommand(ExecutionContext ctx, MushObject player, String name, String command) {
    CommandTable table = table(ctx.database());
    if (name.isEmpty() || table == null) {
      Notify.notify(ctx, player, "Sorry.");
      return;
    }
    AddedCommand.Source source = null;
    if (!command.isEmpty()) {
      source = source(ctx, command);
      if (source == null) {
        Notify.notify(ctx, player, "No such attribute.");
        return;
      }
    }
    Notify.notify(ctx, player, table.deleteCommand(CLocale.toLower(name), source));
  }

  /**
   * {@code do_listcommands}: {@code @listcommands [<name>]} -- each added command's attributes,
   * other names of one as aliases. Alphabetically, where C walks its hash table; for a single
   * command each line starts with its name, where C prints an uninitialized pointer.
   */
  @MushCommand(
      name = "@listcommands",
      perms = CommandAccess.GOD,
      callSequence = CallSequence.ONE_ARG)
  static void listCommands(ExecutionContext ctx, MushObject player, Database db, String name) {
    CommandTable table = table(db);
    if (table == null) {
      Notify.notify(ctx, player, "No added commands found in command table.");
      return;
    }
    name = CLocale.toLower(name);
    if (!name.isEmpty()) {
      CommandEntry old = table.lookup(name);
      if (old == null || !(old.handler() instanceof AddedCommand added)) {
        Notify.notify(ctx, player, name + " not found in command table.");
      } else if (!name.equals(old.name())) {
        Notify.notify(ctx, player, name + ": alias for " + old.name());
      } else {
        list(ctx, player, name, added);
      }
      return;
    }
    boolean any = false;
    for (Map.Entry<String, CommandEntry> named : table.sortedNames().entrySet()) {
      CommandEntry old = named.getValue();
      if (!(old.handler() instanceof AddedCommand added)) {
        continue;
      }
      if (!named.getKey().equals(old.name())) {
        Notify.notify(ctx, player, named.getKey() + ": alias for " + old.name());
        continue;
      }
      any |= list(ctx, player, named.getKey(), added);
    }
    if (!any) {
      Notify.notify(ctx, player, "No added commands found in command table.");
    }
  }

  private static boolean list(
      ExecutionContext ctx, MushObject player, String name, AddedCommand added) {
    boolean any = false;
    for (AddedCommand.Source source : added.sources()) {
      Notify.notify(
          ctx, player, name + ": #" + source.thing().number() + "/" + source.attribute().name());
      any = true;
    }
    return any;
  }

  /**
   * {@code do_hook}: {@code @hook <command>} shows a built-in's hooks; {@code /before} and {@code
   * /after} set one ({@code =<obj>/<attr>}, an attribute of an object one controls) or remove it
   * (nothing after {@code =}); {@code /preserve} and {@code /nopreserve} decide whether hooks put
   * the {@code %q} registers back.
   */
  @MushCommand(
      name = "@hook",
      perms = CommandAccess.GOD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "before",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = HOOK_BEFORE),
        @CommandSwitch(name = "after", minLength = 1, perms = CommandAccess.GOD, key = HOOK_AFTER),
        @CommandSwitch(
            name = "preserve",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = HOOK_PRESERVE),
        @CommandSwitch(
            name = "nopreserve",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = HOOK_NOPRESERVE)
      })
  static void hook(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String commandName,
      String target) {
    CommandTable table = table(db);
    CommandEntry entry = table == null ? null : table.lookup(CLocale.toLower(commandName));
    if (entry == null || entry.has(CallSequence.ADDED)) {
      Notify.notify(ctx, player, "That is not a valid built-in command.");
      return;
    }
    if (key == 0) {
      CommandHooks hooks = table.hooks(entry);
      showHook(ctx, player, db, "Before", hooks == null ? null : hooks.before);
      showHook(ctx, player, db, "After", hooks == null ? null : hooks.after);
      return;
    }
    if ((key & HOOK_PRESERVE) != 0) {
      table.hooksFor(entry).preserve = true;
      Notify.notify(ctx, player, "Hooks will preserve the state of the global registers.");
      return;
    }
    if ((key & HOOK_NOPRESERVE) != 0) {
      table.hooksFor(entry).preserve = false;
      Notify.notify(ctx, player, "Hooks will not preserve the state of the global registers.");
      return;
    }
    if (target.isEmpty()) {
      CommandHooks hooks = table.hooksFor(entry);
      if ((key & HOOK_BEFORE) != 0) {
        hooks.before = null;
      } else {
        hooks.after = null;
      }
      Notify.notify(ctx, player, "Hook removed.");
      return;
    }
    Matching.Target found = Matching.parseAttrib(ctx, target);
    if (found == null) {
      Notify.notify(ctx, player, Matching.NOMATCH_MESSAGE);
      return;
    }
    if (!AttributeAccess.controls(ctx, player, found.thing())) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    AttributeDefinition attribute = found.attribute();
    if (attribute == null) {
      Notify.notify(ctx, player, "No such attribute.");
      return;
    }
    CommandHooks.Hook hook = new CommandHooks.Hook(found.thing().getDbRef(), attribute);
    CommandHooks hooks = table.hooksFor(entry);
    if ((key & HOOK_BEFORE) != 0) {
      hooks.before = hook;
    } else {
      hooks.after = hook;
    }
    Notify.notify(ctx, player, "Hook added.");
  }

  private static void showHook(
      ExecutionContext ctx, MushObject player, Database db, String which, CommandHooks.Hook hook) {
    if (hook == null) {
      Notify.notify(ctx, player, which + " Hook: none");
    } else if (db.attributes().lookup(hook.attribute().name()) != hook.attribute()) {
      Notify.notify(ctx, player, which + " Hook contains bad attribute number.");
    } else {
      Notify.notify(
          ctx, player, which + " Hook: #" + hook.thing().number() + "/" + hook.attribute().name());
    }
  }
}
