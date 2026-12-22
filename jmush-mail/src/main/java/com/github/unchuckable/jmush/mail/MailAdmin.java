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
    boolean everyone = name.isEmpty() && AttributeAccess.isWizard(db, player);
    MushObject target = everyone ? null : statsTarget(ctx, player, name);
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
    if (everyone) {
      spoolStats(ctx, mail, player, full);
    } else {
      playerStats(ctx, mail, player, target, full);
    }
  }

  private static MushObject statsTarget(ExecutionContext ctx, MushObject player, String name) {
    Database db = ctx.database();
    if (name.isEmpty() || CLocale.equalsIgnoreCase(name, "me")) {
      return player;
    }
    MushObject target;
    if (name.charAt(0) == '#') {
      target = db.get(CNumbers.atoi(name, 1, name.length()));
      if (!MushObject.isGood(target) || target.getType() != ObjectType.PLAYER) {
        target = null;
      }
    } else {
      target = ObjectMatching.lookupPlayer(db, player, name);
    }
    if (target == null) {
      ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
      md.matchAbsolute();
      target = md.result();
    }
    return target;
  }

  /** Messages, and their characters, by state. */
  private static final class Tally {
    int read;
    int unread;
    int cleared;
    int readChars;
    int unreadChars;
    int clearedChars;

    void add(MailItem mp, int length) {
      if (mp.has(Mail.M_CLEARED)) {
        cleared++;
        clearedChars += length;
      } else if (mp.isRead()) {
        read++;
        readChars += length;
      } else {
        unread++;
        unreadChars += length;
      }
    }

    int total() {
      return read + unread + cleared;
    }

    int chars() {
      return readChars + unreadChars + clearedChars;
    }

    /** {@code "3 messages sent, 1 unread, 1 cleared"}, and their size if {@code full} has it. */
    String summary(String done, StatsDetail full) {
      return total()
          + " messages "
          + done
          + ", "
          + unread
          + " unread, "
          + cleared
          + " cleared"
          + (full == StatsDetail.SIZES ? ", totalling " + chars() + " characters." : ".");
    }
  }

  /** All the mail there is. */
  private static void spoolStats(
      ExecutionContext ctx, Mail mail, MushObject player, StatsDetail full) {
    Tally all = new Tally();
    for (MailItem mp : mail.all()) {
      all.add(mp, full == StatsDetail.SIZES ? mail.message(mp.number).length() : 0);
    }
    switch (full) {
      case COUNTS ->
          MailSupport.notify(
              ctx, player, "There are " + all.total() + " messages in the mail spool.");
      case STATES ->
          MailSupport.notify(
              ctx,
              player,
              "MAIL: There are "
                  + all.total()
                  + " msgs in the mail spool, "
                  + all.unread
                  + " unread, "
                  + all.cleared
                  + " cleared.");
      case SIZES -> {
        spoolSize(ctx, player, all.read, "old", all.readChars);
        spoolSize(ctx, player, all.unread, "new", all.unreadChars);
        spoolSize(ctx, player, all.cleared, "cleared", all.clearedChars);
      }
    }
  }

  private static void spoolSize(
      ExecutionContext ctx, MushObject player, int count, String state, int chars) {
    MailSupport.notify(
        ctx,
        player,
        "MAIL: There are "
            + count
            + " "
            + state
            + " msgs in the mail spool, totalling "
            + chars
            + " characters.");
  }

  /** What {@code target} has sent and received. */
  private static void playerStats(
      ExecutionContext ctx, Mail mail, MushObject player, MushObject target, StatsDetail full) {
    int who = target.getDbRef().number();
    Tally sent = new Tally();
    Tally received = new Tally();
    String last = "";
    for (MailItem mp : mail.all()) {
      if (mp.from != who && mp.to != who) {
        continue;
      }
      int length = full == StatsDetail.SIZES ? mail.message(mp.number).length() : 0;
      if (mp.from == who) {
        sent.add(mp, length);
      }
      if (mp.to == who) {
        // C's test doesn't count cleared ones: the first other message, else the last cleared one
        if (received.read == 0 && received.unread == 0) {
          last = mp.time;
        }
        received.add(mp, length);
      }
    }
    if (full == StatsDetail.COUNTS) {
      MailSupport.notify(ctx, player, target.getName() + " sent " + sent.total() + " messages.");
      MailSupport.notify(ctx, player, target.getName() + " has " + received.total() + " messages.");
      return;
    }
    MailSupport.notify(ctx, player, "Mail statistics for " + target.getName() + ":");
    MailSupport.notify(ctx, player, sent.summary("sent", full));
    MailSupport.notify(ctx, player, received.summary("received", full));
    if (received.total() > 0) {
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
