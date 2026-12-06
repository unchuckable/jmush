package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;

/**
 * C's global {@code control_flags} ({@code CF_*}), switched by {@code @enable}/{@code @disable}
 * under {@code wiz.c}'s {@code enable_names} (in table order, with each name's minimum
 * abbreviation). All on at startup except {@link #GOD_MONITORING}, as C's {@code cf_init}; not
 * saved. jmush acts on building, interpret, dequeueing, cleaning and logins; the others are
 * remembered only.
 */
public enum ControlFlag {
  /** {@code CF_BUILD}: GLOBAL_BUILD commands for non-builders. */
  BUILDING("building", 1),
  /** {@code CF_CHECKPOINT}: periodic database dumps (jmush doesn't dump yet). */
  CHECKPOINTING("checkpointing", 2),
  /** {@code CF_DBCHECK}: the periodic {@code @dbck}; the mark commands need it off. */
  CLEANING("cleaning", 2),
  /** {@code CF_DEQUEUE}: the queue runs. */
  DEQUEUEING("dequeueing", 1),
  /** {@code CF_GODMONITOR}: commands shown to God (not modeled). */
  GOD_MONITORING("god_monitoring", 1),
  /** {@code CF_IDLECHECK}: idle connections timed out (not modeled). */
  IDLECHECKING("idlechecking", 2),
  /** {@code CF_INTERP}: queueing and GLOBAL_INTERP commands. */
  INTERPRET("interpret", 2),
  /** {@code CF_LOGIN}: non-wizard logins and player creation. */
  LOGINS("logins", 3),
  /** {@code CF_EVENTCHECK}: {@code @cron} and {@code @daily} entries run. */
  EVENTCHECKING("eventchecking", 2);

  private final String cName;
  private final int minLength;

  ControlFlag(String cName, int minLength) {
    this.cName = cName;
    this.minLength = minLength;
  }

  /** The name {@code @enable} takes. */
  public String cName() {
    return cName;
  }

  /**
   * {@code search_nametab(player, enable_names, typed)}: the first flag {@code typed} names (a
   * prefix, ASCII case ignored, at least its minimum length unless it's the whole name), or {@code
   * null}.
   */
  public static ControlFlag find(String typed) {
    int n = typed.length();
    for (ControlFlag flag : values()) {
      if (n <= flag.cName.length()
          && CLocale.regionMatchesIgnoreCase(typed, 0, flag.cName, 0, n)
          && (n >= flag.minLength || n == flag.cName.length())) {
        return flag;
      }
    }
    return null;
  }
}
