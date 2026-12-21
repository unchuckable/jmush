package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.ModifyBits;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.util.List;
import java.util.function.Consumer;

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

  /**
   * One {@code access_nametab} entry: name, minimum abbreviation, bits, and who may see the name
   * listed.
   */
  public record Bits(String name, int minLength, int bits, int perms) {}

  /** C's {@code access_nametab}, in table order. */
  public static List<Bits> names() {
    return ACCESS_NAMES;
  }

  /** C's {@code access_nametab}, in table order ({@code search_nametab} takes the first match). */
  private static final List<Bits> ACCESS_NAMES =
      List.of(
          new Bits("admin", 2, ADMIN, WIZARD),
          new Bits("builder", 6, BUILDER, WIZARD),
          new Bits("dark", 4, DARK, GOD),
          new Bits("disabled", 4, DISABLED, GOD),
          new Bits("global_build", 8, GBL_BUILD, PUBLIC),
          new Bits("global_interp", 8, GBL_INTERP, PUBLIC),
          new Bits("god", 2, GOD, GOD),
          new Bits("head", 2, HEAD, WIZARD),
          new Bits("immortal", 3, IMMORTAL, WIZARD),
          new Bits("marker0", 7, MARKER0, WIZARD),
          new Bits("marker1", 7, MARKER0 << 1, WIZARD),
          new Bits("marker2", 7, MARKER0 << 2, WIZARD),
          new Bits("marker3", 7, MARKER0 << 3, WIZARD),
          new Bits("marker4", 7, MARKER0 << 4, WIZARD),
          new Bits("marker5", 7, MARKER0 << 5, WIZARD),
          new Bits("marker6", 7, MARKER0 << 6, WIZARD),
          new Bits("marker7", 7, MARKER0 << 7, WIZARD),
          new Bits("marker8", 7, MARKER0 << 8, WIZARD),
          new Bits("marker9", 7, MARKER0 << 9, WIZARD),
          new Bits("need_location", 6, LOCATION, PUBLIC),
          new Bits("need_contents", 6, CONTENTS, PUBLIC),
          new Bits("need_player", 6, PLAYER, PUBLIC),
          new Bits("no_haven", 4, NO_HAVEN, PUBLIC),
          new Bits("no_robot", 4, NO_ROBOT, WIZARD),
          new Bits("no_slave", 5, NO_SLAVE, PUBLIC),
          new Bits("no_suspect", 5, NO_SUSPECT, WIZARD),
          new Bits("no_guest", 5, NO_GUEST, WIZARD),
          new Bits("sql", 2, SQL_OK, GOD),
          new Bits("staff", 3, STAFF, WIZARD),
          new Bits("static", 3, STATIC, GOD),
          new Bits("wizard", 3, WIZARD, WIZARD));

  /**
   * {@code search_nametab}: the first entry of {@code table} {@code name} abbreviates, if {@code
   * player} may use it; else null (C's -1 and -2, which its callers treat alike).
   */
  static Switch searchNametab(Database db, MushObject player, List<Switch> table, String name) {
    Switch entry = Switch.find(table, name);
    return entry != null && check(db, player, entry.perms()) ? entry : null;
  }

  /**
   * {@code cf_modify_bits} over {@code access_nametab}: {@code perms} with each space- or
   * tab-separated name's bits set ({@code !name}: cleared), and C's status.
   */
  public static ModifyBits.Result modifyBits(int perms, String names, Consumer<String> tell) {
    return ModifyBits.bits(perms, names, CommandAccess::accessBits, tell);
  }

  /**
   * A name's {@code access_nametab} bits, 0 for none -- and for {@code dark}, whose bit C's {@code
   * f > 0} test reads as negative.
   */
  private static int accessBits(String name) {
    for (Bits entry : ACCESS_NAMES) {
      if (CLocale.minmatch(name, entry.name(), entry.minLength())) {
        return Math.max(entry.bits(), 0);
      }
    }
    return 0;
  }

  /** {@code Invalid_Objtype}: whether {@code perms} rule out {@code player}'s type. */
  static boolean invalidObjectType(MushObject player, int perms) {
    return ((perms & LOCATION) != 0 && !player.getType().hasLocation())
        || ((perms & CONTENTS) != 0 && !player.getType().hasContents())
        || ((perms & PLAYER) != 0 && player.getType() != ObjectType.PLAYER);
  }

  /** Whether the {@code building} switch, off, keeps {@code player} from a GLOBAL_BUILD command. */
  static boolean buildingRefused(Database db, MushObject player, int perms) {
    return (perms & GBL_BUILD) != 0
        && !db.isEnabled(ControlFlag.BUILDING)
        && !AttributeAccess.isBuilder(db, player);
  }
}
