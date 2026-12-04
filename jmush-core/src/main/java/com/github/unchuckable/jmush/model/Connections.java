package com.github.unchuckable.jmush.model;

/**
 * The connections a running server holds, as the game sees them -- a service on the {@link
 * Database}, like its clock. Without a server it's {@link #NONE}: no connection takes the commands.
 */
public interface Connections {

  /** {@code logged_out}'s commands, which act on the connection that typed them. */
  enum LoggedOutCommand {
    DOING,
    LOGOUT,
    OUTPUTPREFIX,
    OUTPUTSUFFIX,
    PUEBLOCLIENT,
    QUIT,
    SESSION,
    WHO
  }

  /** No server: nothing happens. */
  Connections NONE = (player, command, argument) -> {};

  /**
   * {@code logged_out}: {@code player} typed {@code command} -- it applies to the first of the
   * player's connections that isn't idle (the one that typed it, normally).
   */
  void loggedOut(MushObject player, LoggedOutCommand command, String argument);
}
