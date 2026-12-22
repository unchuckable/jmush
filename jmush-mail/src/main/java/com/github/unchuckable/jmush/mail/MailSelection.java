package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import java.util.OptionalLong;

/**
 * {@code mail.c}'s message lists ({@code parse_msglist}, {@code mail_match}): which of a player's
 * messages a command means.
 */
final class MailSelection {

  private MailSelection() {
    // static helpers, do not instantiate
  }

  /** C's {@code struct mail_selector}. */
  record Selector(int low, int high, int flags, int player, int days, int dayComp) {}

  /** {@code parse_msglist}: null (and the complaint to {@code player}) if it doesn't parse. */
  static Selector parseMsglist(ExecutionContext ctx, String msglist, MushObject player) {
    int low = 0;
    int high = 0;
    int flags = 0x0FFF | Mail.M_MSUNREAD;
    int from = 0;
    int days = -1;
    int dayComp = 0;
    String s = msglist.length() > Lbuf.SIZE - 1 ? msglist.substring(0, Lbuf.SIZE - 1) : msglist;
    int p = CLocale.skipSpace(s, 0);
    if (p >= s.length()) {
      return new Selector(low, high, flags, from, days, dayComp);
    }
    char c = s.charAt(p);
    if (CLocale.isDigit(c)) {
      int dash = s.indexOf('-', p);
      if (dash >= 0) {
        low = CNumbers.atoi(s, p, dash);
        if (low <= 0) {
          return invalid(ctx, player, "MAIL: Invalid message range");
        }
        if (dash + 1 >= s.length()) {
          high = 0;
        } else {
          high = CNumbers.atoi(s, dash + 1, s.length());
          if (low > high || high <= 0) {
            return invalid(ctx, player, "MAIL: Invalid message range");
          }
        }
      } else {
        low = CNumbers.atoi(s, p, s.length());
        high = low;
      }
      return new Selector(low, high, flags, from, days, dayComp);
    }
    String rest = s.substring(p + 1);
    switch (c) {
      case '-' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: Invalid message range");
        }
        high = CNumbers.atoi(rest);
        if (high <= 0) {
          return invalid(ctx, player, "MAIL: Invalid message range");
        }
      }
      case '~', '<', '>' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: Invalid age");
        }
        dayComp = c == '~' ? 0 : c == '<' ? -1 : 1;
        days = CNumbers.atoi(rest);
        if (days < 0) {
          return invalid(ctx, player, "MAIL: Invalid age");
        }
      }
      case '#' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: Invalid dbref #");
        }
        from = CNumbers.atoi(rest);
        if (from == 0 || !MushObject.isGood(ctx.database().get(from))) {
          return invalid(ctx, player, "MAIL: Invalid dbref #");
        }
      }
      case '*' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: Invalid player");
        }
        MushObject who = ObjectMatching.lookupPlayer(ctx.database(), player, rest);
        if (who == null) {
          return invalid(ctx, player, "MAIL: Invalid player");
        }
        from = who.getDbRef().number();
      }
      case 'u', 'U' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: U is ambiguous (urgent or unread?)");
        }
        switch (rest.charAt(0)) {
          case 'r', 'R' -> flags = Mail.M_URGENT;
          case 'n', 'N' -> flags = Mail.M_MSUNREAD;
          default -> {
            return invalid(ctx, player, "MAIL: Invalid message specification");
          }
        }
      }
      case 'r', 'R' -> flags = Mail.M_ISREAD;
      case 'c', 'C' -> flags = Mail.M_CLEARED;
      case 't', 'T' -> flags = Mail.M_TAG;
      case 'm', 'M' -> {
        if (rest.isEmpty()) {
          return invalid(ctx, player, "MAIL: M is ambiguous (mass or me?)");
        }
        switch (rest.charAt(0)) {
          case 'a', 'A' -> flags = Mail.M_MASS;
          case 'e', 'E' -> from = player.getDbRef().number();
          default -> {
            return invalid(ctx, player, "MAIL: Invalid message specification");
          }
        }
      }
      default -> {
        return invalid(ctx, player, "MAIL: Invalid message specification");
      }
    }
    return new Selector(low, high, flags, from, days, dayComp);
  }

  private static Selector invalid(ExecutionContext ctx, MushObject player, String message) {
    MailSupport.notify(ctx, player, message);
    return null;
  }

  /** {@code mail_match}: message number {@code num} of a list against the selector. */
  static boolean matches(Database db, MailItem mp, Selector ms, int num, long now) {
    if (ms.low() != 0 && num < ms.low()) {
      return false;
    }
    if (ms.high() != 0 && num > ms.high()) {
      return false;
    }
    if (ms.player() != 0 && mp.from != ms.player()) {
      return false;
    }
    int mpflag = mp.isRead() ? mp.read : (mp.read | Mail.M_MSUNREAD);
    if ((ms.flags() & Mail.M_ALL) == 0 && (ms.flags() & mpflag) == 0) {
      return false;
    }
    if (ms.days() != -1) {
      OptionalLong sent = CTime.seconds(db, mp.time);
      if (sent.isEmpty()) {
        return false;
      }
      long diffdays = (now - sent.getAsLong()) / 86400;
      return Integer.signum((int) diffdays - ms.days()) == ms.dayComp();
    }
    return true;
  }

  /** What a message-list walk does with each selected message, numbered as the player sees it. */
  interface SelectedMessage {
    void apply(MailItem mp, int number);
  }

  /**
   * C's message-list walk: the player's messages in the current folder (with {@code allFolders} and
   * {@code M_ALL} selected, in every folder), numbered from 1, each that {@code ms} selects handed
   * to {@code action}; returns how many were.
   */
  static int forSelected(
      Database db,
      Mail mail,
      MushObject player,
      Selector ms,
      boolean allFolders,
      SelectedMessage action) {
    int folder = MailFolders.playerFolder(db, player);
    boolean every = allFolders && (ms.flags() & Mail.M_ALL) != 0;
    long now = MailSupport.now(db);
    int i = 0;
    int selected = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (every || mp.folder() == folder) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          selected++;
          action.apply(mp, i);
        }
      }
    }
    return selected;
  }
}
