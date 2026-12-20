package com.github.unchuckable.jmush.log;

import com.github.unchuckable.jmush.config.LogOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the server logs, by C's log classes ({@code logoptions_nametab}): each is a logger of its
 * own ({@code jmush.<name>}), switched by the {@code log} directive's bit for it, so a Logback
 * configuration can route or silence each. {@link #SERVER} is {@code LOG_ALWAYS}: never switched
 * off. The entries themselves are jmush's own, not C's texts (logs aren't compatibility surface).
 */
public enum LogCategory {
  ACCOUNTING("accounting", "accounting"),
  ALL_COMMANDS("command.all", "all_commands"),
  BAD_COMMANDS("command.bad", "bad_commands"),
  BUGS("bug", "bugs"),
  CHECKPOINTS("checkpoint", "checkpoints"),
  CONFIG_CHANGES("config", "config_changes"),
  CREATE("create", "create"),
  KEYBOARD_COMMANDS("command.keyboard", "keyboard_commands"),
  KILLING("kill", "killing"),
  LOGINS("login", "logins"),
  NETWORK("net", "network"),
  PROBLEMS("problem", "problems"),
  SECURITY("security", "security"),
  SHOUTS("shout", "shouts"),
  STARTUP("startup", "startup"),
  SUSPECT_COMMANDS("command.suspect", "suspect_commands"),
  TIME_USAGE("timeuse", "time_usage"),
  WIZARD("wizard", "wizard"),
  SERVER("server", null);

  private final Logger logger;
  private final int bit;

  LogCategory(String name, String option) {
    this.logger = LoggerFactory.getLogger("jmush." + name);
    this.bit = option == null ? LogOptions.ALWAYS : bitOf(option);
  }

  private static int bitOf(String option) {
    for (LogOptions.Entry entry : LogOptions.EVENTS) {
      if (entry.name().equals(option)) {
        return entry.bit();
      }
    }
    throw new IllegalStateException("no log option " + option);
  }

  /** The logger, {@code jmush.<name>}. */
  public Logger logger() {
    return logger;
  }

  /** Its bit in {@code mudconf.log_options} ({@link LogOptions#EVENTS}). */
  public int bit() {
    return bit;
  }
}
