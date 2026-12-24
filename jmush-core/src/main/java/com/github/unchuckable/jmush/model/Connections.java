package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.config.MushConfig;
import java.util.List;
import java.util.function.Function;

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
    INFO,
    QUIT,
    SESSION,
    WHO
  }

  /** {@code @timewarp}'s server timers ({@code mudstate.*_counter}). */
  enum Timer {
    /** {@code dump_counter}: the next checkpoint. */
    DUMP,
    /** {@code check_counter}: the next automatic {@code @dbck}. */
    CHECK,
    /** {@code idle_counter}: the next idle check. */
    IDLE,
    /** {@code events_counter}: the next minute {@code @cron} looks at. */
    EVENTS
  }

  /**
   * One logged-in connection: whose, its descriptor number, and when it logged in and last typed
   * (epoch seconds).
   */
  record Connected(MushObject player, int port, long connectedAt, long lastTime) {}

  /** {@code DESC_ITER_CONN}: the logged-in connections, newest first; a snapshot. */
  default List<Connected> connected() {
    return List.of();
  }

  /** {@code desc_reload}: {@code player}'s {@code Timeout} attribute changed. */
  default void reloadTimeout(MushObject player) {}

  /** No server: nothing happens. */
  Connections NONE = (player, command, argument) -> {};

  /**
   * {@code logged_out}: {@code player} typed {@code command} -- it applies to the first of the
   * player's connections that isn't idle (the one that typed it, normally).
   */
  void loggedOut(MushObject player, LoggedOutCommand command, String argument);

  /**
   * {@code boot_off}: every connection of {@code player} is told {@code message} (if not empty) and
   * closed; how many there were.
   */
  default int boot(MushObject player, String message) {
    return 0;
  }

  /**
   * {@code boot_by_port(port, no_god, message)}: closes the connection with that descriptor number
   * (unless it's God's and {@code noGod}), after {@code message}; how many were closed.
   */
  default int bootPort(int port, boolean noGod, String message) {
    return 0;
  }

  /**
   * The text files ({@code fcache}), in C's order: the names {@code @readcache} reports and the
   * {@code *_file} directives naming them.
   */
  enum TextFile {
    CONNECT("Conn", MushConfig::connectFile),
    BADSITE("Conn/Badsite", MushConfig::badsiteFile),
    DOWN("Conn/Down", MushConfig::downFile),
    FULL("Conn/Full", MushConfig::fullFile),
    GUEST("Conn/Guest", MushConfig::guestFile),
    REGISTER("Conn/Reg", MushConfig::connectRegFile),
    NEWUSER("Crea/Newuser", MushConfig::newuserFile),
    CREATE_REGISTER("Crea/RegFail", MushConfig::registerCreateFile),
    MOTD("Motd", MushConfig::motdFile),
    WIZMOTD("Wizmotd", MushConfig::wizardMotdFile),
    QUIT("Quit", MushConfig::quitFile),
    HTMLCONN("Conn/Html", MushConfig::htmlConnectFile);

    private final String description;
    private final Function<MushConfig, String> path;

    TextFile(String description, Function<MushConfig, String> path) {
      this.description = description;
      this.path = path;
    }

    /** The name {@code @readcache} reports. */
    public String description() {
      return description;
    }

    /** The file's path as {@code config} names it. */
    public String path(MushConfig config) {
      return path.apply(config);
    }
  }

  /** {@code fcache_send}: the file, straight to each of {@code player}'s connections. */
  default void sendFile(MushObject player, TextFile file) {}

  /**
   * {@code do_doing}'s message: every connection of {@code player} shows {@code doing} in WHO; how
   * many there were (none: C's "Not connected.").
   */
  default int setDoing(MushObject player, String doing) {
    return 0;
  }

  /**
   * Takes one command from {@code player}'s command quota (a request of the HTTP API costs one, as
   * a typed line does) -- from a connection that has some left; false if none has. True without a
   * server.
   */
  default boolean spendQuota(MushObject player) {
    return true;
  }

  /** {@code @shutdown}: stops the server after this command (the final dump follows). */
  default void shutdown() {}

  /** Whether {@link #restart} keeps anyone connected: the server is behind a relay. */
  default boolean canRestart() {
    return false;
  }

  /** {@code @restart}: stops the server after this command, for a new one to take over. */
  default void restart() {}

  /** {@code @timewarp}: {@code timer} comes {@code seconds} sooner. */
  default void warpTimer(Timer timer, int seconds) {}

  /**
   * Seconds until {@code timer} next fires ({@code mudstate.*_counter - now}, {@code @list
   * params}); 0 without a server.
   */
  default int timerRemaining(Timer timer) {
    return 0;
  }

  /**
   * {@code fcache_load}: the server reads its text files again; C's "File sizes: ..." report, or
   * null without a server.
   */
  default String reloadTextFiles() {
    return null;
  }

  /** {@code get_doing}: the {@code @doing} of {@code player}'s first connection, or null. */
  default String doing(MushObject player) {
    return null;
  }

  /** A connection's input being collected raw, such as {@code @script}'s upload. */
  interface LineCapture {
    /**
     * Takes the next line, as typed (tabs and 8-bit characters included, an empty one too; one that
     * was cut for length ends in NUL). Non-null ends the capture: what to tell the player.
     */
    String line(String line);

    /** Typed lines that would bring a new connection to this state ({@code @restart}). */
    List<String> replay();
  }

  /** Whether {@code player} is typing the command being run (not the queue or another object). */
  default boolean isTyping(MushObject player) {
    return false;
  }

  /**
   * Gives the next lines of the connection {@code player} is typing on to {@code capture}; false if
   * {@link #isTyping} is.
   */
  default boolean capture(MushObject player, LineCapture capture) {
    return false;
  }

  /**
   * A player's pending {@code @program} (C's {@code PROG}): who started it ({@code wait_cause},
   * whose commands run) and the {@code %q} registers they'll have. The commands are the player's
   * {@code ProgCmd} attribute.
   */
  record Program(DbRef programmer, String[] registers) {}

  /** The {@code @program} {@code player} is in, or null. */
  default Program program(MushObject player) {
    return null;
  }

  /** Every connection of {@code player} waits for {@code program}'s input, prompted. */
  default void startProgram(MushObject player, Program program) {}

  /** Takes {@code player} out of its {@code @program}: lines are commands again. */
  default void endProgram(MushObject player) {}
}
