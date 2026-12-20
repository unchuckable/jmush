package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Administrative powers: {@code powers.c}'s {@code gen_powers} table (3.0-p4), in table order. The
 * constant name is C's power name uppercased ({@code see_all} is {@link #SEE_ALL}). No listing
 * restrictions: every power's {@code listperm} is public in 3.0.
 */
public enum Power {
  QUOTA,
  CHOWN_ANYTHING,
  ANNOUNCE,
  BOOT,
  HALT,
  CONTROL_ALL,
  EXPANDED_WHO,
  SEE_ALL,
  PROG,
  FIND_UNFINDABLE,
  FREE_MONEY,
  FREE_QUOTA,
  HIDE,
  IDLE,
  SEARCH,
  LONG_FINGERS,
  COMM_ALL,
  SEE_QUEUE,
  SEE_HIDDEN,
  WATCH_LOGINS,
  POLL,
  NO_DESTROY,
  GUEST,
  STAT_ANY,
  STEAL_MONEY,
  TEL_ANYWHERE,
  TEL_ANYTHING,
  UNKILLABLE,
  PASS_LOCKS,
  BUILDER,
  LINK_VARIABLE,
  LINK_TO_ANYTHING,
  OPEN_ANYWHERE,
  USE_SQL;

  /**
   * Who may give it, until {@code power_access} says otherwise ({@code ph_god}, {@code ph_wiz}).
   */
  public Flag.Setter setter() {
    return switch (this) {
      case CONTROL_ALL, GUEST, USE_SQL -> Flag.Setter.GOD;
      default -> Flag.Setter.WIZARD;
    };
  }

  /** {@code find_power}: exact C name, case-insensitive. */
  public static Optional<Power> forName(String name) {
    return Optional.ofNullable(BY_NAME.get(CLocale.toUpper(name)));
  }

  private static final Map<String, Power> BY_NAME = new HashMap<>();

  static {
    for (Power power : values()) {
      BY_NAME.put(power.name(), power);
    }
  }
}
