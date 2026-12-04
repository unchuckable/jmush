package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;

/**
 * {@code command.h}'s {@code CA_*} permission bits and {@code command.c}'s {@code check_access}.
 */
public final class CommandAccess {

  public static final int PUBLIC = 0x00000000;
  public static final int GOD = 0x00000001;
  public static final int WIZARD = 0x00000002;
  public static final int BUILDER = 0x00000004;
  public static final int IMMORTAL = 0x00000008;
  public static final int STAFF = 0x00000010;
  public static final int HEAD = 0x00000020;
  public static final int SQL_OK = 0x00000040;
  public static final int ADMIN = 0x00000080;
  public static final int NO_HAVEN = 0x00000100;
  public static final int NO_ROBOT = 0x00000200;
  public static final int NO_SLAVE = 0x00000400;
  public static final int NO_SUSPECT = 0x00000800;
  public static final int NO_GUEST = 0x00001000;
  public static final int MARKER0 = 0x00002000;
  public static final int GBL_BUILD = 0x00800000;
  public static final int GBL_INTERP = 0x01000000;
  public static final int DISABLED = 0x02000000;
  public static final int STATIC = 0x04000000;
  public static final int LOCATION = 0x10000000;
  public static final int CONTENTS = 0x20000000;
  public static final int PLAYER = 0x40000000;

  /** {@code CF_DARK}: not listed (only {@code @list} shows it). */
  public static final int DARK = 0x80000000;

  /** The ten {@code CA_MARKER*} bits, {@link #MARKER0} up. */
  private static final int MARKERS_MASK = 0x3ff * MARKER0;

  /**
   * The bits {@code check_access} counts as requirements: with any of them set, the player must
   * meet at least one ({@link #GOD} never, as God has passed already).
   */
  private static final int REQUIREMENTS =
      GOD | WIZARD | ADMIN | BUILDER | STAFF | HEAD | IMMORTAL | SQL_OK | MARKERS_MASK;

  private static final Flag[] MARKERS = {
    Flag.MARKER0, Flag.MARKER1, Flag.MARKER2, Flag.MARKER3, Flag.MARKER4,
    Flag.MARKER5, Flag.MARKER6, Flag.MARKER7, Flag.MARKER8, Flag.MARKER9
  };

  private CommandAccess() {
    // static helpers, do not instantiate
  }

  /** {@code check_access(player, mask)}. */
  public static boolean check(Database db, MushObject player, int mask) {
    if ((mask & (DISABLED | STATIC)) != 0) {
      return false;
    }
    if (AttributeAccess.isGod(player)) {
      return true;
    }
    boolean wizard = AttributeAccess.isWizard(db, player);
    if ((mask & REQUIREMENTS) != 0 && !meetsAny(db, player, mask, wizard)) {
      return false;
    }
    if (!wizard) {
      MushObject owner = db.get(player.getOwner());
      boolean ownerHas = owner != null;
      if (((mask & NO_HAVEN) != 0 && ownerHas && owner.hasFlag(Flag.HAVEN))
          || ((mask & NO_ROBOT) != 0
              && player.getType() == ObjectType.PLAYER
              && player.hasFlag(Flag.ROBOT))
          || ((mask & NO_SLAVE) != 0 && ownerHas && owner.hasFlag(Flag.SLAVE))
          || ((mask & NO_SUSPECT) != 0 && ownerHas && owner.hasFlag(Flag.SUSPECT))
          || ((mask & NO_GUEST) != 0 && player.hasPower(Power.GUEST))) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether {@code player} meets at least one of the requirement bits in {@code mask} -- what C's
   * {@code succ}/{@code fail} counters decide.
   */
  private static boolean meetsAny(Database db, MushObject player, int mask, boolean wizard) {
    if ((mask & WIZARD) != 0 && wizard) {
      return true;
    }
    if ((mask & (ADMIN | BUILDER)) != 0) {
      boolean wizRoy = wizard || AttributeAccess.isRoyalty(player);
      if (((mask & ADMIN) != 0 && wizRoy)
          || ((mask & BUILDER) != 0 && (wizRoy || player.hasPower(Power.BUILDER)))) {
        return true;
      }
    }
    if (((mask & STAFF) != 0 && player.hasFlag(Flag.STAFF))
        || ((mask & HEAD) != 0 && player.hasFlag(Flag.HEAD))
        || ((mask & IMMORTAL) != 0 && immortal(db, player))
        || ((mask & SQL_OK) != 0 && player.hasPower(Power.USE_SQL))) {
      return true;
    }
    for (int i = 0; i < MARKERS.length; i++) {
      if ((mask & (MARKER0 << i)) != 0 && player.hasFlag(MARKERS[i])) {
        return true;
      }
    }
    return false;
  }

  /** {@code Immortal(x)}: IMMORTAL, or an owner's IMMORTAL that {@code x} inherits. */
  private static boolean immortal(Database db, MushObject x) {
    if (x.hasFlag(Flag.IMMORTAL)) {
      return true;
    }
    MushObject owner = db.get(x.getOwner());
    return owner != null && owner.hasFlag(Flag.IMMORTAL) && AttributeAccess.inherits(db, x);
  }
}
