package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Quotas;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Locale;

/**
 * {@code quota.c}: {@code @quota}, which shows and sets building quotas (see {@link Quotas}). C's
 * wizard log lines aren't written (jmush has no log yet).
 */
public final class QuotaCommands {

  static final int QUOTA_SET = 1;
  static final int QUOTA_FIX = 2;
  static final int QUOTA_TOT = 4;
  static final int QUOTA_REM = 8;
  static final int QUOTA_ALL = 16;
  static final int QUOTA_ROOM = 32;
  static final int QUOTA_EXIT = 64;
  static final int QUOTA_THING = 128;
  static final int QUOTA_PLAYER = 256;

  private QuotaCommands() {
    // command provider, do not instantiate
  }

  /**
   * {@code do_quota}: {@code @quota [<player>[=<value>]]} shows a player's quota (one's own by
   * default) and, for wizards, sets it -- the limit, or with {@code /remaining} what remains, of
   * the total or with {@code /room}, {@code /exit}, {@code /thing} or {@code /player} one type's;
   * {@code /fix} recomputes what remains from what the player owns ({@code /total}: the limit from
   * what remains), {@code /all} (God) does it for every player. Mortals only see their own, and
   * only with {@code quotas} on.
   */
  @MushCommand(
      name = "@quota",
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "all",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = QUOTA_ALL,
            multiple = true),
        @CommandSwitch(name = "fix", minLength = 1, perms = CommandAccess.WIZARD, key = QUOTA_FIX),
        @CommandSwitch(
            name = "remaining",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_REM,
            multiple = true),
        @CommandSwitch(name = "set", minLength = 1, perms = CommandAccess.WIZARD, key = QUOTA_SET),
        @CommandSwitch(
            name = "total",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_TOT,
            multiple = true),
        @CommandSwitch(
            name = "room",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_ROOM,
            multiple = true),
        @CommandSwitch(
            name = "exit",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_EXIT,
            multiple = true),
        @CommandSwitch(
            name = "thing",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_THING,
            multiple = true),
        @CommandSwitch(
            name = "player",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = QUOTA_PLAYER,
            multiple = true)
      })
  private static void quota(
      ExecutionContext ctx, MushObject player, Database db, int key, String arg1, String arg2) {
    boolean wizard = AttributeAccess.isWizard(db, player);
    if (!(db.config().quotas() || wizard)) {
      Notify.notifyQuiet(ctx, player, "Quotas are not enabled.");
      return;
    }
    if ((key & QUOTA_TOT) != 0 && (key & QUOTA_REM) != 0) {
      Notify.notifyQuiet(ctx, player, "Illegal combination of switches.");
      return;
    }
    boolean set = false;
    int value = 0;
    if ((key & QUOTA_ALL) != 0) {
      if (arg1 != null && !arg1.isEmpty()) {
        value = CNumbers.atoi(arg1);
        set = true;
        if (value < 0) {
          Notify.notify(ctx, player, "Illegal quota value.");
          return;
        }
      } else if ((key & (QUOTA_SET | QUOTA_FIX)) != 0) {
        set = true;
      }
      showHeader(ctx, player);
      for (int i = 0; i < db.top(); i++) {
        MushObject x = db.get(i);
        if (x != null && x.getType() == ObjectType.PLAYER) {
          if (set) {
            mung(db, x, key, value);
            logQuota(db, player, x, value);
          }
          show(ctx, player, x);
        }
      }
      return;
    }
    MushObject who;
    if (arg1 == null || arg1.isEmpty()) {
      who = db.get(player.getOwner());
    } else {
      who = ObjectMatching.lookupPlayer(db, player, arg1);
    }
    if (!MushObject.isGood(who)) {
      Notify.notifyQuiet(ctx, player, "Not found.");
      return;
    }
    boolean hasValue = arg2 != null && !arg2.isEmpty();
    if (!wizard && (hasValue || !player.getOwner().equals(who.getDbRef()))) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (hasValue) {
      set = true;
      value = CNumbers.atoi(arg2);
      if (value < 0) {
        Notify.notify(ctx, player, "Illegal quota value.");
        return;
      }
    } else if ((key & QUOTA_FIX) != 0) {
      set = true;
    }
    if (set) {
      mung(db, who, key, value);
      logQuota(db, player, who, value);
    }
    showHeader(ctx, player);
    show(ctx, player, who);
  }

  private static void logQuota(Database db, MushObject player, MushObject who, int value) {
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("target", GameLog.object(who))
        .addKeyValue("value", value)
        .log("quota changed");
  }

  /** {@code mung_quotas}. */
  private static void mung(Database db, MushObject player, int key, int value) {
    if ((key & QUOTA_FIX) != 0) {
      int[] owned = countOwned(db, player);
      if ((key & QUOTA_TOT) != 0) {
        // the limits become what remains plus what is used: only the total is recomputed
        int[] remaining = Quotas.load(player, BuiltinAttributes.RQUOTA);
        remaining[Quotas.ALL] += owned[Quotas.ALL];
        Quotas.save(remaining, player, BuiltinAttributes.QUOTA);
      } else {
        int[] limits = Quotas.load(player, BuiltinAttributes.QUOTA);
        for (int i = 0; i < Quotas.SLOTS; i++) {
          limits[i] -= owned[i];
        }
        Quotas.save(limits, player, BuiltinAttributes.RQUOTA);
      }
    } else if ((key & QUOTA_ROOM) != 0) {
      adjust(player, Quotas.ROOM, value, key);
    } else if ((key & QUOTA_EXIT) != 0) {
      adjust(player, Quotas.EXIT, value, key);
    } else if ((key & QUOTA_THING) != 0) {
      adjust(player, Quotas.THING, value, key);
    } else if ((key & QUOTA_PLAYER) != 0) {
      adjust(player, Quotas.PLAYER, value, key);
    } else {
      adjust(player, Quotas.ALL, value, key);
    }
  }

  /**
   * {@code count_objquota}: the quota {@code player}'s objects use (in the total slot) and how many
   * rooms, exits, things and players it owns -- GOING objects other than rooms left out.
   */
  private static int[] countOwned(Database db, MushObject player) {
    int[] owned = new int[Quotas.SLOTS];
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null
          || !x.getOwner().equals(player.getDbRef())
          || (x.hasFlag(Flag.GOING) && x.getType() != ObjectType.ROOM)) {
        continue;
      }
      switch (x.getType()) {
        case ROOM, EXIT, THING, PLAYER -> {
          owned[Quotas.ALL] += Quotas.cost(db, x.getType());
          owned[Quotas.slot(x.getType())]++;
        }
        default -> {
          // not counted
        }
      }
    }
    return owned;
  }

  /**
   * {@code adjust_quota}: sets slot {@code slot}'s limit to {@code value}, moving what remains by
   * as much ({@code /remaining}: sets what remains, moving the limit).
   */
  private static void adjust(MushObject player, int slot, int value, int key) {
    int[] limits = Quotas.load(player, BuiltinAttributes.QUOTA);
    int[] remaining = Quotas.load(player, BuiltinAttributes.RQUOTA);
    if ((key & QUOTA_REM) != 0) {
      limits[slot] += value - remaining[slot];
      remaining[slot] = value;
    } else {
      remaining[slot] += value - limits[slot];
      limits[slot] = value;
    }
    Quotas.save(limits, player, BuiltinAttributes.QUOTA);
    Quotas.save(remaining, player, BuiltinAttributes.RQUOTA);
  }

  /** {@code show_quota_header}. */
  private static void showHeader(ExecutionContext ctx, MushObject player) {
    Notify.notifyQuiet(
        ctx,
        player,
        ctx.database().config().typedQuotas()
            ? "Name            : Quot - Lim  Room - Lim  Exit - Lim  Thin - Lim  Play - Lim"
            : "Name            : Quot - Lim");
  }

  /**
   * {@code print_objquota}: the victim's used quota ({@code Quota} minus {@code RQuota}) and its
   * limits, per type with {@code typed_quotas}; {@code N/A} limits for the free.
   */
  private static void show(ExecutionContext ctx, MushObject player, MushObject victim) {
    Database db = ctx.database();
    int[] limits = Quotas.load(victim, BuiltinAttributes.QUOTA);
    int[] remaining = Quotas.load(victim, BuiltinAttributes.RQUOTA);
    int slots = db.config().typedQuotas() ? Quotas.SLOTS : 1;
    boolean free = Quotas.isFree(db, victim);
    StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%-16s:", victim.getName()));
    for (int i = 0; i < slots; i++) {
      line.append(i == 0 ? " " : "  ");
      line.append(String.format(Locale.ROOT, "%4d - ", limits[i] - remaining[i]));
      line.append(free ? "N/A" : String.format(Locale.ROOT, "%3d", limits[i]));
    }
    Notify.notifyQuiet(ctx, player, line.toString());
  }
}
