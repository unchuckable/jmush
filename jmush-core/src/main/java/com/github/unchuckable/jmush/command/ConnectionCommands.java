package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Connections.LoggedOutCommand;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.List;

/**
 * The connection commands a connected player can type -- C's {@code logged_out} entries ({@code
 * quit}, {@code logout}, {@code who}, {@code doing}, {@code session}, {@code outputprefix}, {@code
 * outputsuffix}, {@code puebloclient}); they act on the typing connection through the database's
 * {@link com.github.unchuckable.jmush.model.Connections}; and {@code info}. Also {@code
 * netcommon.c}'s {@code @doing}.
 */
final class ConnectionCommands {

  private ConnectionCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    return List.of(
        entry("doing", LoggedOutCommand.DOING, CallSequence.ONE_ARG),
        entry("quit", LoggedOutCommand.QUIT, CallSequence.NO_ARGS),
        entry("logout", LoggedOutCommand.LOGOUT, CallSequence.NO_ARGS),
        entry("who", LoggedOutCommand.WHO, CallSequence.ONE_ARG),
        entry("session", LoggedOutCommand.SESSION, CallSequence.ONE_ARG),
        entry("outputprefix", LoggedOutCommand.OUTPUTPREFIX, CallSequence.ONE_ARG),
        entry("outputsuffix", LoggedOutCommand.OUTPUTSUFFIX, CallSequence.ONE_ARG),
        entry("puebloclient", LoggedOutCommand.PUEBLOCLIENT, CallSequence.ONE_ARG),
        entry("info", LoggedOutCommand.INFO, CallSequence.NO_ARGS));
  }

  private static CommandEntry entry(String name, LoggedOutCommand command, int callSequence) {
    return new CommandEntry(
        name,
        List.of(),
        CommandAccess.PUBLIC,
        0,
        callSequence,
        call -> call.ctx().database().connections().loggedOut(call.player(), command, call.arg1()));
  }

  private static final int DOING_MESSAGE = 0;
  private static final int DOING_HEADER = 1;
  private static final int DOING_POLL = 2;

  /** {@code DOING_LEN}: the size of C's buffer for a {@code @doing} text. */
  private static final int DOING_LEN = 41;

  /**
   * {@code do_doing}: one's WHO text on every connection ({@code /message}, the default), the
   * header over that column ({@code /header}, for those who may poll; empty restores {@code
   * Doing}), or that header shown ({@code /poll}). Texts are cut to 40 characters (36 and a reset
   * when there's a color in them), with a warning.
   */
  @MushCommand(
      name = "@doing",
      perms = CommandAccess.PUBLIC,
      callSequence = CallSequence.ONE_ARG,
      switches = {
        @CommandSwitch(name = "header", minLength = 1, key = DOING_HEADER),
        @CommandSwitch(name = "message", minLength = 1, key = DOING_MESSAGE),
        @CommandSwitch(name = "poll", minLength = 1, key = DOING_POLL)
      })
  static void doing(ExecutionContext ctx, MushObject player, Database db, int key, String arg) {
    if (Notify.refusedInRequest(ctx, player)) {
      return;
    }
    boolean quiet = player.hasFlag(Flag.QUIET);
    if (key == DOING_MESSAGE) {
      Doing sane = saneDoing(db, arg);
      if (db.connections().setDoing(player, sane.text()) == 0) {
        Notify.notify(ctx, player, "Not connected.");
        return;
      }
      warnLost(ctx, player, sane.lost());
      if (!quiet) {
        Notify.notify(ctx, player, "Set.");
      }
    } else if (key == DOING_HEADER) {
      if (!player.hasPower(Power.POLL) && !AttributeAccess.isWizard(db, player)) {
        Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
      if (arg.isEmpty()) {
        db.setDoingHeader(Database.DEFAULT_DOING_HEADER);
      } else {
        Doing sane = saneDoing(db, arg);
        db.setDoingHeader(sane.text());
        warnLost(ctx, player, sane.lost());
      }
      if (!quiet) {
        Notify.notify(ctx, player, "Set.");
      }
    } else {
      Notify.notify(ctx, player, "Poll: " + db.doingHeader());
    }
  }

  private static void warnLost(ExecutionContext ctx, MushObject player, int lost) {
    if (lost > 0) {
      Notify.notify(ctx, player, "Warning: " + lost + " characters lost.");
    }
  }

  /**
   * {@code sane_doing}: tabs and line breaks become spaces, and the text is cut to fit C's buffer
   * ({@code safe_copy_str}) -- with a color in it, four characters shorter and a reset after. The
   * text, and how many characters were lost.
   */
  private static Doing saneDoing(Database db, String arg) {
    String text = arg.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    boolean ansi = db.config().ansiColors() && text.indexOf(Ansi.ESC) >= 0;
    int max = ansi ? DOING_LEN - 5 : DOING_LEN - 1;
    int lost = Math.max(0, text.length() - max);
    String kept = lost > 0 ? text.substring(0, max) : text;
    return new Doing(ansi ? kept + Ansi.NORMAL : kept, lost);
  }

  /** A {@code @doing} text as kept, and how many characters were cut off it. */
  private record Doing(String text, int lost) {}
}
