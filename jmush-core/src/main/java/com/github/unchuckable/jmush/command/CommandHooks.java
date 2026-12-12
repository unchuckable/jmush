package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * A built-in command's {@code @hook}s: C's {@code CMDENT} {@code pre_hook}/{@code post_hook} and
 * its {@code CS_PRESERVE} bit. Kept by the {@link CommandTable} per command (every name of it
 * shares them; a {@code cmd/switch} alias is a command of its own and has none, C's "known
 * problem").
 */
final class CommandHooks {

  /** C's {@code HOOKENT}: the object and attribute a hook evaluates. */
  record Hook(DbRef thing, AttributeDefinition attribute) {}

  /** {@code pre_hook}: evaluated before the command's arguments are; null for none. */
  Hook before;

  /** {@code post_hook}: evaluated after the command ran; null for none. */
  Hook after;

  /** {@code CS_PRESERVE}: the {@code %q} registers are put back after each hook. */
  boolean preserve;

  CommandHooks copy() {
    CommandHooks copy = new CommandHooks();
    copy.before = before;
    copy.after = after;
    copy.preserve = preserve;
    return copy;
  }

  boolean isEmpty() {
    return before == null && after == null && !preserve;
  }

  /**
   * {@code CALL_PRE_HOOK}/{@code CALL_POST_HOOK}: {@code process_hook} for {@code hooks}' before
   * (or after) hook, if it has one -- the attribute's own text (no parents) evaluated by its
   * object, the command's executor as enactor, the command's {@code %0}-{@code %9}, no function
   * check ({@code EV_FIGNORE}); the result is dropped, only side effects count.
   */
  static void run(ExecutionContext ctx, CommandHooks hooks, boolean before) {
    if (hooks == null) {
      return;
    }
    Hook hook = before ? hooks.before : hooks.after;
    if (hook == null) {
      return;
    }
    MushObject thing = ctx.database().get(hook.thing());
    if (thing == null) {
      return;
    }
    AttributeValue value = thing.getAttribute(hook.attribute());
    String text = value == null ? "" : value.text();
    CommandState.RegisterSnapshot saved = hooks.preserve ? ctx.command().saveRegisters() : null;
    ExecutionContext frame = ctx.withFrame(thing, ctx.getExecutor(), ctx.getArguments());
    ctx.parser().evaluate(frame, text, EvalFlags.FIGNORE);
    if (saved != null) {
      ctx.command().restoreRegisters(saved);
    }
  }

  /**
   * The hooks of the built-in {@code name} as C's {@code goto_cmdp}/{@code enter_cmdp}/{@code
   * leave_cmdp} hold it -- the original command, even when an {@code @addcommand} has taken its
   * name; null for none.
   */
  static CommandHooks ofBuiltin(Database db, String name) {
    CommandProcessor processor = db.extension(CommandProcessor.class);
    if (processor == null) {
      return null;
    }
    CommandTable table = processor.table();
    return table.hooks(table.builtin(name));
  }
}
