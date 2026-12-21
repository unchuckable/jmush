package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * C's bit encodings of what jmush keeps as enums: object types and flags ({@code flags.h}, the
 * words of {@code flags.c}'s {@code gen_flags}), powers ({@code powers.h}, {@code powers.c}'s
 * {@code gen_powers}) and attribute flags ({@code attrs.h}, {@link AttributeFlag#bit}).
 */
final class CBits {

  /** {@code TYPE_MASK}: the type is the low bits of the first flag word. */
  static final int TYPE_MASK = 0x7;

  /**
   * {@code A_LIST}: C's internal attribute listing an object's attribute numbers, never saved here.
   */
  static final int A_LIST = 253;

  /** {@code ATR_INFO_CHAR}: an attribute value carrying its owner and flags starts with it. */
  static final char ATR_INFO_CHAR = '\001';

  private record Bit(int word, int mask) {}

  private static final Map<Flag, Bit> FLAGS = new EnumMap<>(Flag.class);
  private static final Map<Power, Bit> POWERS = new EnumMap<>(Power.class);

  static {
    flag(Flag.ABODE, 0x00000002);
    flag(Flag.BLIND, 0x08000000);
    flag(Flag.CHOWN_OK, 0x00040000);
    flag(Flag.DARK, 0x00000040);
    flag(Flag.FLOATING, 0x00000004);
    flag(Flag.GOING, 0x00004000);
    flag(Flag.HAVEN, 0x00000400);
    flag(Flag.INHERIT, 0x02000000);
    flag(Flag.JUMP_OK, 0x00000080);
    flag(Flag.KEY, 0x00000001);
    flag(Flag.LINK_OK, 0x00000020);
    flag(Flag.MONITOR, 0x00008000);
    flag(Flag.NOSPOOF, 0x04000000);
    flag(Flag.OPAQUE, 0x00800000);
    flag(Flag.QUIET, 0x00000800);
    flag(Flag.STICKY, 0x00000100);
    flag(Flag.TRACE, 0x00002000);
    flag(Flag.UNFINDABLE, 0x00000008);
    flag(Flag.VISUAL, 0x00100000);
    flag(Flag.WIZARD, 0x00000010);
    flag(Flag.ANSI, 0x00000200);
    flag(Flag.PARENT_OK, 0x00000010);
    flag(Flag.ROYALTY, 0x20000000);
    flag(Flag.AUDIBLE, 0x40000000);
    flag(Flag.BOUNCE, 0x00200000);
    flag(Flag.CONNECTED, 0x40000000);
    flag(Flag.DESTROY_OK, 0x00000200);
    flag(Flag.ENTER_OK, 0x00080000);
    flag(Flag.FIXED, 0x00000800);
    flag(Flag.UNINSPECTED, 0x00001000);
    flag(Flag.HALTED, 0x00001000);
    flag(Flag.IMMORTAL, 0x00200000);
    flag(Flag.GAGGED, 0x00040000);
    flag(Flag.CONSTANT, 0x00800000);
    flag(Flag.LIGHT, 0x00000020);
    flag(Flag.MYOPIC, 0x00010000);
    flag(Flag.AUDITORIUM, 0x00000100);
    flag(Flag.ZONE, 0x00002000);
    flag(Flag.PUPPET, 0x00020000);
    flag(Flag.TERSE, 0x80000000);
    flag(Flag.ROBOT, 0x08000000);
    flag(Flag.SAFE, 0x10000000);
    flag(Flag.TRANSPARENT, 0x00000008);
    flag(Flag.SUSPECT, 0x10000000);
    flag(Flag.VERBOSE, 0x01000000);
    flag(Flag.STAFF, 0x00010000);
    flag(Flag.SLAVE, 0x80000000);
    flag(Flag.CONTROL_OK, 0x00400000);
    flag(Flag.STOP, 0x00100000);
    flag(Flag.COMMANDS, 0x00080000);
    flag(Flag.NOBLEED, 0x00008000);
    flag(Flag.VACATION, 0x01000000);
    flag(Flag.HEAD, 0x00000400);
    flag(Flag.WATCHER, 0x20000000);
    flag(Flag.HAS_DAILY, 0x00020000);
    flag(Flag.HAS_STARTUP, 0x00400000);
    flag(Flag.HAS_FORWARDLIST, 0x00000080);
    flag(Flag.HAS_LISTEN, 0x00000040);
    flag(Flag.PLAYER_MAILS, 0x02000000);
    flag(Flag.HTML, 0x04000000);
    flag(Flag.MARKER0, 0x00400000);
    flag(Flag.MARKER1, 0x00800000);
    flag(Flag.MARKER2, 0x01000000);
    flag(Flag.MARKER3, 0x02000000);
    flag(Flag.MARKER4, 0x04000000);
    flag(Flag.MARKER5, 0x08000000);
    flag(Flag.MARKER6, 0x10000000);
    flag(Flag.MARKER7, 0x20000000);
    flag(Flag.MARKER8, 0x40000000);
    flag(Flag.MARKER9, 0x80000000);
    power(Power.QUOTA, 1, 0x00000001);
    power(Power.CHOWN_ANYTHING, 1, 0x00000002);
    power(Power.ANNOUNCE, 1, 0x00000004);
    power(Power.BOOT, 1, 0x00000008);
    power(Power.HALT, 1, 0x00000010);
    power(Power.CONTROL_ALL, 1, 0x00000020);
    power(Power.EXPANDED_WHO, 1, 0x00000040);
    power(Power.SEE_ALL, 1, 0x00000080);
    power(Power.PROG, 1, 0x00008000);
    power(Power.FIND_UNFINDABLE, 1, 0x00000100);
    power(Power.FREE_MONEY, 1, 0x00000200);
    power(Power.FREE_QUOTA, 1, 0x00000400);
    power(Power.HIDE, 1, 0x00000800);
    power(Power.IDLE, 1, 0x00001000);
    power(Power.SEARCH, 1, 0x00002000);
    power(Power.LONG_FINGERS, 1, 0x00004000);
    power(Power.COMM_ALL, 1, 0x00080000);
    power(Power.SEE_QUEUE, 1, 0x00100000);
    power(Power.SEE_HIDDEN, 1, 0x00200000);
    power(Power.WATCH_LOGINS, 1, 0x00400000);
    power(Power.POLL, 1, 0x00800000);
    power(Power.NO_DESTROY, 1, 0x01000000);
    power(Power.GUEST, 1, 0x02000000);
    power(Power.STAT_ANY, 1, 0x08000000);
    power(Power.STEAL_MONEY, 1, 0x10000000);
    power(Power.TEL_ANYWHERE, 1, 0x20000000);
    power(Power.TEL_ANYTHING, 1, 0x40000000);
    power(Power.UNKILLABLE, 1, 0x80000000);
    power(Power.PASS_LOCKS, 1, 0x04000000);
    power(Power.BUILDER, 2, 0x00000001);
    power(Power.LINK_VARIABLE, 2, 0x00000002);
    power(Power.LINK_TO_ANYTHING, 2, 0x00000004);
    power(Power.OPEN_ANYWHERE, 2, 0x00000008);
    power(Power.USE_SQL, 2, 0x00000010);
    if (FLAGS.size() != Flag.values().length || POWERS.size() != Power.values().length) {
      throw new IllegalStateException("a flag or power without its C bit");
    }
  }

  private CBits() {}

  /** {@code flag}'s bit in its word ({@link Flag#word}). */
  private static void flag(Flag flag, int mask) {
    FLAGS.put(flag, new Bit(flag.word(), mask));
  }

  private static void power(Power power, int word, int mask) {
    POWERS.put(power, new Bit(word, mask));
  }

  /** {@code TYPE_ROOM} (0) to {@code TYPE_GARBAGE} (5); null for C's other values. */
  static ObjectType type(int flags1) {
    int type = flags1 & TYPE_MASK;
    ObjectType[] types = ObjectType.values();
    return type < types.length ? types[type] : null;
  }

  /** The flags set in C's three words; {@code unknown} gets the bits no flag has, per word. */
  static Set<Flag> flags(int[] words, int[] unknown) {
    Set<Flag> flags = EnumSet.noneOf(Flag.class);
    int[] left = words.clone();
    left[0] &= ~TYPE_MASK;
    for (Map.Entry<Flag, Bit> e : FLAGS.entrySet()) {
      Bit bit = e.getValue();
      if ((words[bit.word() - 1] & bit.mask()) != 0) {
        flags.add(e.getKey());
        left[bit.word() - 1] &= ~bit.mask();
      }
    }
    System.arraycopy(left, 0, unknown, 0, left.length);
    return flags;
  }

  /** The powers set in C's two words; {@code unknown} gets the bits no power has. */
  static Set<Power> powers(int[] words, int[] unknown) {
    Set<Power> powers = EnumSet.noneOf(Power.class);
    int[] left = words.clone();
    for (Map.Entry<Power, Bit> e : POWERS.entrySet()) {
      Bit bit = e.getValue();
      if ((words[bit.word() - 1] & bit.mask()) != 0) {
        powers.add(e.getKey());
        left[bit.word() - 1] &= ~bit.mask();
      }
    }
    System.arraycopy(left, 0, unknown, 0, left.length);
    return powers;
  }

  /** C's three flag words for an object of {@code type} with {@code flags}. */
  static int[] flagWords(ObjectType type, Set<Flag> flags) {
    int[] words = {type.ordinal(), 0, 0};
    for (Flag flag : flags) {
      Bit bit = FLAGS.get(flag);
      words[bit.word() - 1] |= bit.mask();
    }
    return words;
  }

  /** C's two power words for {@code powers}. */
  static int[] powerWords(Set<Power> powers) {
    int[] words = new int[2];
    for (Power power : powers) {
      Bit bit = POWERS.get(power);
      words[bit.word() - 1] |= bit.mask();
    }
    return words;
  }

  /** C's {@code AF_*} bits for {@code flags}. */
  static int attributeBits(Set<AttributeFlag> flags) {
    int bits = 0;
    for (AttributeFlag flag : flags) {
      bits |= flag.bit();
    }
    return bits;
  }

  /** An attribute's flags from C's {@code AF_*} bits; {@code unknown[0]} gets the rest. */
  static Set<AttributeFlag> attributeFlags(int bits, int[] unknown) {
    Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
    int left = bits;
    for (AttributeFlag flag : AttributeFlag.values()) {
      if ((bits & flag.bit()) != 0) {
        flags.add(flag);
        left &= ~flag.bit();
      }
    }
    unknown[0] = left;
    return flags;
  }
}
