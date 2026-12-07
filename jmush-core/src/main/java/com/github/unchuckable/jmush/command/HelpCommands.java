package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.List;

/**
 * {@code help.c}'s commands: one per configured help file ({@code help}, {@code wizhelp} -- for
 * wizards -- and the config's {@code helpfile}/{@code raw_helpfile} lines), generated from the
 * config as C's {@code add_helpfile} makes them, each showing a topic of its {@link HelpFile}.
 */
final class HelpCommands {

  /** {@code HELP_RAWHELP}: the key bit of a file whose lines aren't evaluated. */
  static final int RAW = 0x08000000;

  // help_write's exec(): EV_NO_COMPRESS | EV_FIGNORE | EV_EVAL
  private static final EvalFlags HELP_FLAGS = EvalFlags.FIGNORE.withSpaceCompression(false);

  private HelpCommands() {}

  /** The command for help file {@code number}: {@code CS_ONE_ARG}, {@code do_help}. */
  static CommandEntry entry(MushConfig.HelpFileLine line, int number) {
    return CommandEntry.builder()
        .name(line.command())
        // main() gives wizhelp CA_WIZARD after adding it
        .perms(line.command().equals("wizhelp") ? CommandAccess.WIZARD : 0)
        .key(number | (line.raw() ? RAW : 0))
        .callSequence(CallSequence.ONE_ARG)
        .handler(HelpCommands::help)
        .build();
  }

  /** {@code do_help}. */
  private static void help(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    HelpFile file = HelpFiles.of(ctx.database()).file(call.key() & ~RAW);
    write(ctx, call.player(), call.arg1(), file, (call.key() & RAW) == 0);
  }

  /** {@code help_write}: the topic's lines, or the topics it matches as a pattern. */
  static void write(
      ExecutionContext ctx, MushObject player, String topic, HelpFile file, boolean eval) {
    String key = topic.isEmpty() ? "help" : CLocale.toLower(topic);
    int position = file.position(key);
    if (position < 0) {
      List<String> matches = file.matching(key);
      if (matches.isEmpty()) {
        Notify.notify(ctx, player, "No entry for '" + key + "'.");
        return;
      }
      Notify.notify(ctx, player, "Here are the entries which match '" + key + "':");
      StringBuilder list = new StringBuilder();
      for (String match : matches) {
        Lbuf.appendSafeStr(list, match);
        Lbuf.appendTruncating(list, "  ");
      }
      Notify.notify(ctx, player, list.toString());
      return;
    }
    ExecutionContext frame = eval ? ctx.withFrame(player, player, List.of()) : null;
    for (String line : file.lines(position)) {
      if (eval) {
        Notify.notify(ctx, player, ctx.parser().evaluate(frame, line, HELP_FLAGS).asString());
      } else {
        Notify.notify(ctx, player, line);
      }
    }
  }
}
