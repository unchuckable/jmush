package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.Connections.LoggedOutCommand;
import java.util.List;

/**
 * The connection commands a connected player can type -- C's {@code logged_out} entries ({@code
 * quit}, {@code logout}, {@code who}, {@code doing}, {@code session}, {@code outputprefix}, {@code
 * outputsuffix}, {@code puebloclient}); they act on the typing connection through the database's
 * {@link com.github.unchuckable.jmush.model.Connections}. ({@code info} isn't ported yet.)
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
        entry("puebloclient", LoggedOutCommand.PUEBLOCLIENT, CallSequence.ONE_ARG));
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
}
