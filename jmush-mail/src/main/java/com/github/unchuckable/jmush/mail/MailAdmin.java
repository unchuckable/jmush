package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.OptionalLong;

/** {@code mail.c}'s administration: {@code /nuke}, {@code /debug}, statistics and expiry. */
final class MailAdmin {

  private MailAdmin() {
    // static helpers, do not instantiate
  }

  /** {@code do_mail_nuke}: God empties every mailbox. */
  static void nuke(ExecutionContext ctx, Mail mail, MushObject player) {
    if (!AttributeAccess.isGod(player)) {
      MailSupport.notify(ctx, player, "The postal service issues a warrant for your arrest.");
      return;
    }
    for (MailItem mp : mail.allCopy()) {
      mail.remove(mp);
    }
    MailSupport.notify(ctx, player, "You annihilate the post office. All messages cleared.");
  }

  /** {@code do_mail_debug}: {@code clear}, {@code sanity} or {@code fix}. */
  static void debug(
      ExecutionContext ctx, Mail mail, MushObject player, String action, String victim) {
    Database db = ctx.database();
    if (!AttributeAccess.isWizard(db, player)) {
      MailSupport.notify(ctx, player, "Go get some bugspray.");
      return;
    }
    TextRules text = db.text();
    if (NameMatching.stringPrefix(text, "clear", 0, action)) {
      MushObject target = ObjectMatching.lookupPlayer(db, player, victim);
      if (target == null) {
        ObjectMatching md = ObjectMatching.init(ctx, player, victim, null);
        md.matchAbsolute();
        target = md.result();
      }
      if (target == null) {
        MailSupport.notify(ctx, player, victim + ": no such player.");
        return;
      }
      MailReading.flags(ctx, mail, target, "", Mail.M_CLEARED, false);
      MailReading.purge(ctx, mail, target);
      MailSupport.notify(
          ctx, player, "Mail cleared for " + target.getName() + "(" + target.getDbRef() + ").");
    } else if (NameMatching.stringPrefix(text, "sanity", 0, action)) {
      for (MailItem mp : mail.all()) {
        MushObject to = db.get(mp.to);
        if (!MushObject.isGood(to)) {
          MailSupport.notify(ctx, player, "Bad object #" + mp.to + " has mail.");
        } else if (to.getType() != ObjectType.PLAYER) {
          MailSupport.notify(
              ctx, player, to.getName() + "(#" + mp.to + ") has mail but is not a player.");
        }
      }
      MailSupport.notify(ctx, player, "Mail sanity check completed.");
    } else if (NameMatching.stringPrefix(text, "fix", 0, action)) {
      for (MailItem mp : mail.allCopy()) {
        MushObject to = db.get(mp.to);
        if (!MushObject.isGood(to) || to.getType() != ObjectType.PLAYER) {
          MailSupport.notify(ctx, player, "Fixing mail for #" + mp.to + ".");
          mail.remove(mp);
        }
      }
      MailSupport.notify(ctx, player, "Mail sanity fix completed.");
    } else {
      MailSupport.notify(ctx, player, "That is not a debugging option.");
    }
  }

  /** How much {@code @mail/stats} tells: C's {@code full} 0, 1 and 2. */
  enum StatsDetail {
    /** {@code /stats}: counts. */
    COUNTS,
    /** {@code /dstats}: by state (read, unread, cleared). */
    STATES,
    /** {@code /fstats}: by state, with their sizes in characters. */
    SIZES
  }

  /** {@code do_mail_stats}. */
  static void stats(
      ExecutionContext ctx, Mail mail, MushObject player, String name, StatsDetail full) {
    Database db = ctx.database();
    MushObject target;
    boolean everyone = false;
    if (name.isEmpty()) {
      if (AttributeAccess.isWizard(db, player)) {
        everyone = true;
        target = null;
      } else {
        target = player;
      }
    } else if (name.charAt(0) == '#') {
      target = db.get(CNumbers.atoi(name, 1, name.length()));
      if (!MushObject.isGood(target) || target.getType() != ObjectType.PLAYER) {
        target = null;
      }
    } else if (CLocale.equalsIgnoreCase(name, "me")) {
      target = player;
    } else {
      target = ObjectMatching.lookupPlayer(db, player, name);
    }
    if (target == null && !everyone) {
      ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
      md.matchAbsolute();
      target = md.result();
    }
    if (target == null && !everyone) {
      MailSupport.notify(ctx, player, name + ": No such player.");
      return;
    }
    if (!AttributeAccess.isWizard(db, player) && target != player) {
      MailSupport.notify(ctx, player, "The post office protects privacy!");
      return;
    }
    int cost = db.config().searchCost();
    if (!Money.payFor(db, player, cost)) {
      MailSupport.notify(
          ctx,
          player,
          "Finding mail stats costs "
              + cost
              + " "
              + (cost == 1 ? db.config().moneyNameSingular() : db.config().moneyNamePlural())
              + ".");
      return;
    }
    int fc = 0;
    int fr = 0;
    int fu = 0;
    int tc = 0;
    int tr = 0;
    int tu = 0;
    int fchars = 0;
    int tchars = 0;
    int cchars = 0;
    if (everyone) {
      if (full == StatsDetail.COUNTS) {
        int count = 0;
        for (MailItem mp : mail.all()) {
          count++;
        }
        MailSupport.notify(ctx, player, "There are " + count + " messages in the mail spool.");
      } else if (full == StatsDetail.STATES) {
        for (MailItem mp : mail.all()) {
          if (mp.has(Mail.M_CLEARED)) {
            fc++;
          } else if (mp.isRead()) {
            fr++;
          } else {
            fu++;
          }
        }
        MailSupport.notify(
            ctx,
            player,
            "MAIL: There are "
                + (fc + fr + fu)
                + " msgs in the mail spool, "
                + fu
                + " unread, "
                + fc
                + " cleared.");
      } else {
        for (MailItem mp : mail.all()) {
          int length = mail.message(mp.number).length();
          if (mp.has(Mail.M_CLEARED)) {
            fc++;
            cchars += length;
          } else if (mp.isRead()) {
            fr++;
            fchars += length;
          } else {
            fu++;
            tchars += length;
          }
        }
        MailSupport.notify(
            ctx,
            player,
            "MAIL: There are "
                + fr
                + " old msgs in the mail spool, totalling "
                + fchars
                + " characters.");
        MailSupport.notify(
            ctx,
            player,
            "MAIL: There are "
                + fu
                + " new msgs in the mail spool, totalling "
                + tchars
                + " characters.");
        MailSupport.notify(
            ctx,
            player,
            "MAIL: There are "
                + fc
                + " cleared msgs in the mail spool, totalling "
                + cchars
                + " characters.");
      }
      return;
    }
    int who = target.getDbRef().number();
    if (full == StatsDetail.COUNTS) {
      for (MailItem mp : mail.all()) {
        if (mp.from == who) {
          fr++;
        }
        if (mp.to == who) {
          tr++;
        }
      }
      MailSupport.notify(ctx, player, target.getName() + " sent " + fr + " messages.");
      MailSupport.notify(ctx, player, target.getName() + " has " + tr + " messages.");
      return;
    }
    String last = "";
    for (MailItem mp : mail.all()) {
      if (mp.from == who) {
        if (mp.has(Mail.M_CLEARED)) {
          fc++;
        } else if (mp.isRead()) {
          fr++;
        } else {
          fu++;
        }
        if (full == StatsDetail.SIZES) {
          fchars += mail.message(mp.number).length();
        }
      }
      if (mp.to == who) {
        if (tr == 0 && tu == 0) {
          last = mp.time;
        }
        if (mp.has(Mail.M_CLEARED)) {
          tc++;
        } else if (mp.isRead()) {
          tr++;
        } else {
          tu++;
        }
        if (full == StatsDetail.SIZES) {
          tchars += mail.message(mp.number).length();
        }
      }
    }
    MailSupport.notify(ctx, player, "Mail statistics for " + target.getName() + ":");
    if (full == StatsDetail.STATES) {
      MailSupport.notify(
          ctx, player, (fc + fr + fu) + " messages sent, " + fu + " unread, " + fc + " cleared.");
      MailSupport.notify(
          ctx,
          player,
          (tc + tr + tu) + " messages received, " + tu + " unread, " + tc + " cleared.");
    } else {
      MailSupport.notify(
          ctx,
          player,
          (fc + fr + fu)
              + " messages sent, "
              + fu
              + " unread, "
              + fc
              + " cleared, totalling "
              + fchars
              + " characters.");
      MailSupport.notify(
          ctx,
          player,
          (tc + tr + tu)
              + " messages received, "
              + tu
              + " unread, "
              + tc
              + " cleared, totalling "
              + tchars
              + " characters.");
    }
    if (tc + tr + tu > 0) {
      MailSupport.notify(ctx, player, "Last is dated " + last);
    }
  }

  /**
   * {@code check_mail_expiration}: at each dump, mail older than {@code mail_expiration} days goes
   * unless it is marked safe.
   */
  static void expire(Database db, Mail mail) {
    if (mail.expiration < 0) {
      return;
    }
    long now = MailSupport.now(db);
    long expireSecs = mail.expiration * 86400L;
    for (MailItem mp : mail.allCopy()) {
      OptionalLong then = CTime.seconds(db, mp.time);
      if (then.isPresent() && now - then.getAsLong() > expireSecs && !mp.has(Mail.M_SAFE)) {
        mail.remove(mp);
      }
    }
  }

  /** {@code ExpMail}: wizards. */
  static boolean expMail(Database db, MushObject player) {
    return AttributeAccess.isWizard(db, player);
  }
}
