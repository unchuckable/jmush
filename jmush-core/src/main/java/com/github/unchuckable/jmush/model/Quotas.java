package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CNumbers;

/**
 * {@code quota.c}'s and {@code predicates.c}'s building quotas. A player's {@code Quota} attribute
 * holds its limits and {@code RQuota} what remains, each as five numbers: the total, then rooms,
 * exits, things and players (C's {@code QTYPE_*} slots). Only the total counts unless {@code
 * typed_quotas} is on; nothing is checked or charged unless {@code quotas} is on.
 */
public final class Quotas {

  /** {@code QTYPE_ALL}: the total. */
  public static final int ALL = 0;

  /** {@code QTYPE_ROOM}. */
  public static final int ROOM = 1;

  /** {@code QTYPE_EXIT}. */
  public static final int EXIT = 2;

  /** {@code QTYPE_THING}. */
  public static final int THING = 3;

  /** {@code QTYPE_PLAYER}. */
  public static final int PLAYER = 4;

  /** How many numbers a quota attribute holds. */
  public static final int SLOTS = 5;

  private Quotas() {
    // static helpers, do not instantiate
  }

  /**
   * {@code load_quota}: the space-separated numbers of {@code x}'s own {@code which} attribute
   * ({@code atoi} each); all zero when it is empty. Slots the text doesn't reach are 0 -- C leaves
   * them uninitialized.
   */
  public static int[] load(MushObject x, AttributeDefinition which) {
    int[] quota = new int[SLOTS];
    AttributeValue value = x == null ? null : x.getAttribute(which);
    if (value == null) {
      return quota;
    }
    String text = value.text();
    int i = 0;
    int pos = 0;
    int length = text.length();
    while (i < SLOTS) {
      // strtok_r(..., " "): runs of spaces separate, leading ones are skipped
      while (pos < length && text.charAt(pos) == ' ') {
        pos++;
      }
      if (pos >= length) {
        break;
      }
      int end = pos;
      while (end < length && text.charAt(end) != ' ') {
        end++;
      }
      quota[i++] = CNumbers.atoi(text, pos, end);
      pos = end;
    }
    return quota;
  }

  /** {@code save_quota}: writes the five numbers into {@code x}'s {@code which} attribute. */
  public static void save(int[] quota, MushObject x, AttributeDefinition which) {
    x.setAttribute(which, format(quota));
  }

  /** The text {@code save_quota} writes: the five numbers, space-separated. */
  public static String format(int... quota) {
    return quota[0] + " " + quota[1] + " " + quota[2] + " " + quota[3] + " " + quota[4];
  }

  /** {@code type_quota}: the slot for objects of {@code type} (anything else counts as a thing). */
  public static int slot(ObjectType type) {
    return switch (type) {
      case ROOM -> ROOM;
      case EXIT -> EXIT;
      case PLAYER -> PLAYER;
      default -> THING;
    };
  }

  /**
   * The quota one object of {@code type} uses ({@code room_quota}, {@code exit_quota}, {@code
   * thing_quota}, {@code player_quota}); 1 for any other type, as {@code destroy_obj} and {@code
   * do_chown} start out.
   */
  public static int cost(Database db, ObjectType type) {
    return switch (type) {
      case ROOM -> db.config().roomQuota();
      case EXIT -> db.config().exitQuota();
      case THING -> db.config().thingQuota();
      case PLAYER -> db.config().playerQuota();
      default -> 1;
    };
  }

  /** {@code Free_Quota}: the FREE_QUOTA power, or a wizard. */
  public static boolean isFree(Database db, MushObject x) {
    return x != null && (x.hasPower(Power.FREE_QUOTA) || AttributeAccess.isWizard(db, x));
  }

  /**
   * {@code canpayquota(player, who, cost, objtype)}: whether {@code who}'s owner has {@code cost}
   * of its remaining total (unless {@code who} or its owner is free) and, with {@code
   * typed_quotas}, some of the type's quota left -- that one excused by {@code player}'s freedom,
   * as in C, not {@code who}'s. Nothing to pay always succeeds.
   */
  public static boolean canPay(
      Database db, MushObject player, MushObject who, int cost, ObjectType type) {
    if (cost <= 0) {
      return true;
    }
    MushObject owner = db.get(who.getOwner());
    int[] remaining = load(owner, BuiltinAttributes.RQUOTA);
    if (remaining[ALL] - cost < 0 && !isFree(db, who) && !isFree(db, owner)) {
      return false;
    }
    if (db.config().typedQuotas()) {
      MushObject playerOwner = db.get(player.getOwner());
      if (remaining[slot(type)] <= 0 && !isFree(db, player) && !isFree(db, playerOwner)) {
        return false;
      }
    }
    return true;
  }

  /**
   * {@code add_quota(who, payment, type)}: {@code who}'s owner gets {@code payment} more remaining
   * total quota and, with {@code typed_quotas}, as much more of slot {@code slot}.
   */
  public static void add(Database db, MushObject who, int payment, int slot) {
    MushObject owner = db.get(who.getOwner());
    if (owner == null) {
      return;
    }
    int[] remaining = load(owner, BuiltinAttributes.RQUOTA);
    remaining[ALL] += payment;
    if (db.config().typedQuotas()) {
      remaining[slot] += payment;
    }
    save(remaining, owner, BuiltinAttributes.RQUOTA);
  }

  /** {@code pay_quota}: {@code who}'s owner uses up {@code cost} (a negative one refunds). */
  public static void pay(Database db, MushObject who, int cost, ObjectType type) {
    if (cost != 0) {
      add(db, who, -cost, slot(type));
    }
  }
}
