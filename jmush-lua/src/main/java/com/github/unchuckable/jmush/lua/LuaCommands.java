package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandSwitch;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Queue;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * {@code @lua <object>/<attribute>/<function>=<args>} queues a call for a script of an object one
 * controls, as {@code @trigger} does an attribute; {@code @lua/eval <code>} runs typed code as the
 * wizard typing it. {@code /run} is what the queued call is.
 */
public final class LuaCommands {

  private static final int EVAL = 1;
  private static final int RUN = 2;

  private static final Pattern FUNCTION = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

  private LuaCommands() {}

  @MushCommand(
      name = "@lua",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.UNPARSE | CallSequence.NOSQUISH,
      switches = {
        @CommandSwitch(name = "eval", minLength = 1, key = EVAL),
        @CommandSwitch(name = "run", minLength = 3, key = RUN)
      })
  static void lua(ExecutionContext ctx, MushObject player, Database db, int key, String line) {
    // the whole line, spaces kept: the argument is what follows the command word
    String text = line.substring(CLocale.skipNonSpace(line, 0)).strip();
    if (key == EVAL) {
      eval(ctx, player, db, text);
      return;
    }
    ParseTo cursor = new ParseTo(text, db.config().spaceCompress());
    String spec = evaluate(ctx, cursor.next('=', ParseTo.STRIP | ParseTo.STRIP_TS)).strip();
    List<String> args = new ArrayList<>();
    while (!cursor.done()) {
      args.add(
          evaluate(ctx, cursor.next(',', ParseTo.STRIP | ParseTo.STRIP_LS | ParseTo.STRIP_TS)));
    }
    int slash = spec.lastIndexOf('/');
    String function = spec.substring(slash + 1);
    Matching.Target target = slash < 0 ? null : Matching.parseAttrib(ctx, spec.substring(0, slash));
    if (slash < 0 || !FUNCTION.matcher(function).matches()) {
      Notify.notify(ctx, player, "Usage: @lua <object>/<attribute>/<function>=<args>");
      return;
    }
    if (target == null || target.attribute() == null) {
      Notify.notify(ctx, player, "No such script.");
      return;
    }
    if (key == RUN) {
      if (target.thing() != player) {
        Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
      try {
        LuaScripts.call(ctx, spec.substring(0, slash), function, args);
      } catch (LuaEngine.Failed e) {
        Notify.notify(ctx, db.get(player.getOwner()), "#-1 LUA ERROR: " + e.getMessage());
      }
      return;
    }
    if (!AttributeAccess.controls(ctx, player, target.thing())) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (args.size() > 10) {
      Notify.notify(ctx, player, "At most 10 arguments.");
      return;
    }
    StringBuilder command = new StringBuilder("@lua/run me/").append(target.attribute().name());
    command.append('/').append(function);
    for (int i = 0; i < args.size(); i++) {
      command.append(i == 0 ? '=' : ',').append('%').append(i);
    }
    Queue.add(
        ctx,
        target.thing(),
        ctx.getEnactor(),
        command.toString(),
        args,
        ctx.command().registerTexts());
  }

  private static String evaluate(ExecutionContext ctx, String text) {
    return ctx.parser().evaluate(ctx, text, EvalFlags.DEFAULT).asString();
  }

  private static void eval(ExecutionContext ctx, MushObject player, Database db, String code) {
    if (ctx.getEnactor() != player
        || !db.connections().isTyping(player)
        || !AttributeAccess.isWizard(db, player)) {
      Notify.notify(ctx, player, "Only a wizard can type @lua/eval.");
      return;
    }
    try {
      List<String> results = LuaCall.evaluate(LuaEngine.of(ctx), ctx, code);
      if (!results.isEmpty()) {
        Notify.notify(ctx, player, String.join("  ", results));
      }
    } catch (LuaEngine.Failed e) {
      Notify.notify(ctx, player, "#-1 LUA ERROR: " + e.getMessage());
    }
  }
}
