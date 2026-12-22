package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.ArrayList;
import java.util.Locale;

/**
 * {@code mail.c}'s commands on messages in a mailbox: reading, listing, flags, filing, {@code
 * /review}, {@code /retract}, purging and counting.
 */
final class MailReading {

  private MailReading() {
    // static helpers, do not instantiate
  }

  /** {@code do_mail_flags}: tag, untag, clear, unclear or mark safe. */
  static void flags(
      ExecutionContext ctx,
      Mail mail,
      MushObject player,
      String msglist,
      int flag,
      boolean negate) {
    Database db = ctx.database();
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int selected =
        MailSelection.forSelected(
            db,
            mail,
            player,
            ms,
            true,
            (mp, i) -> {
              if (negate) {
                mp.read &= ~flag;
              } else {
                mp.read |= flag;
              }
              switch (flag) {
                case Mail.M_TAG ->
                    MailSupport.notify(
                        ctx, player, "MAIL: Msg #" + i + (negate ? " untagged." : " tagged."));
                case Mail.M_CLEARED -> {
                  if (!mp.isRead() && !negate) {
                    MailSupport.notify(
                        ctx,
                        player,
                        "MAIL: Unread Msg #"
                            + i
                            + " cleared! Use @mail/unclear "
                            + i
                            + " to recover.");
                  } else {
                    MailSupport.notify(
                        ctx, player, "MAIL: Msg #" + i + (negate ? " uncleared." : " cleared."));
                  }
                }
                case Mail.M_SAFE ->
                    MailSupport.notify(ctx, player, "MAIL: Msg #" + i + " marked safe.");
                default -> {}
              }
            });
    if (selected == 0) {
      MailSupport.notify(ctx, player, "MAIL: You don't have any matching messages!");
    }
  }

  /** {@code do_mail_file}. */
  static void file(
      ExecutionContext ctx, Mail mail, MushObject player, String msglist, String folder) {
    Database db = ctx.database();
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int foldernum = MailFolders.parseFolder(db, player, folder);
    if (foldernum == -1) {
      MailSupport.notify(ctx, player, "MAIL: Invalid folder specification");
      return;
    }
    int selected =
        MailSelection.forSelected(
            db,
            mail,
            player,
            ms,
            true,
            (mp, i) -> {
              mp.read &= Mail.M_FMASK;
              mp.read |= foldernum << 8;
              MailSupport.notify(ctx, player, "MAIL: Msg " + i + " filed in folder " + foldernum);
            });
    if (selected == 0) {
      MailSupport.notify(ctx, player, "MAIL: You don't have any matching messages!");
    }
  }

  /** {@code do_mail_read}. */
  static void read(ExecutionContext ctx, Mail mail, MushObject player, String msglist) {
    Database db = ctx.database();
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int folder = MailFolders.playerFolder(db, player);
    int selected =
        MailSelection.forSelected(
            db,
            mail,
            player,
            ms,
            false,
            (mp, i) -> {
              String text = mail.message(mp.number);
              MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
              MailSupport.notify(
                  ctx,
                  player,
                  String.format(
                      Locale.ROOT,
                      "%-3d         From:  %-"
                          + MailSupport.NAME_WIDTH
                          + "s  At: %-25s  %s\r\n"
                          + "Fldr   : %-2d Status: %s\r\nTo     : %-65s\r\nSubject: %-65s",
                      i,
                      MailSupport.name(db, mp.from),
                      mp.time,
                      MailSupport.connectedFor(db, player, mp.from) ? " (Conn)" : "      ",
                      folder,
                      MailSupport.statusString(mp),
                      MailComposing.nameList(db, mp.tolist),
                      mp.subject));
              MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
              MailSupport.notify(ctx, player, text);
              MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
              mp.read |= Mail.M_ISREAD;
            });
    if (selected == 0) {
      MailSupport.notify(ctx, player, "MAIL: You don't have that many matching messages!");
    }
  }

  /** {@code do_mail_list}: with {@code sub}, subjects; else times. */
  static void list(
      ExecutionContext ctx, Mail mail, MushObject player, String msglist, boolean sub) {
    Database db = ctx.database();
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int folder = MailFolders.playerFolder(db, player);
    MailSupport.notify(
        ctx,
        player,
        "--------------------------"
            + (folder > 9 ? "" : "-")
            + "   MAIL: Folder "
            + folder
            + "   ----------------------------");
    MailSelection.forSelected(
        db,
        mail,
        player,
        ms,
        false,
        (mp, i) -> MailSupport.notify(ctx, player, listLine(db, mail, player, mp, i, sub)));
    MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
  }

  private static String listLine(
      Database db, Mail mail, MushObject player, MailItem mp, int i, boolean sub) {
    int length = mail.message(mp.number).length();
    if (sub) {
      return String.format(
          Locale.ROOT,
          "[%s] %-3d (%4d) From: %-" + MailSupport.NAME_WIDTH + "s Sub: %.25s",
          MailSupport.statusChars(mp),
          i,
          length,
          MailSupport.name(db, mp.from),
          mp.subject);
    }
    return String.format(
        Locale.ROOT,
        "[%s] %-3d (%4d) From: %-" + MailSupport.NAME_WIDTH + "s At: %s %s",
        MailSupport.statusChars(mp),
        i,
        length,
        MailSupport.name(db, mp.from),
        listTime(mp.time),
        MailSupport.connectedFor(db, player, mp.from) ? "Conn" : " ");
  }

  /** {@code mail_list_time}: {@code ctime()} text without the seconds. */
  private static String listTime(String time) {
    StringBuilder out = new StringBuilder();
    int p = 0;
    for (int i = 0; i < 16 && p < time.length(); i++) {
      out.append(time.charAt(p++));
    }
    for (int i = 0; i < 3 && p < time.length(); i++) {
      p++;
    }
    for (int i = 0; i < 5 && p < time.length(); i++) {
      out.append(time.charAt(p++));
    }
    return out.toString();
  }

  /** {@code do_mail_review}: what {@code player} sent to {@code name}, in every folder. */
  static void review(
      ExecutionContext ctx, Mail mail, MushObject player, String name, String msglist) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, player, name);
    if (target == null) {
      MailSupport.notify(ctx, player, "MAIL: No such player.");
      return;
    }
    int me = player.getDbRef().number();
    if (msglist.isEmpty()) {
      String tname = target.getName();
      MailSupport.notify(
          ctx,
          player,
          MailSupport.dashes((63 - tname.length()) >> 1)
              + "   MAIL: "
              + tname
              + "   "
              + MailSupport.dashes((64 - tname.length()) >> 1));
      int i = 0;
      for (MailItem mp : mail.box(target.getDbRef().number())) {
        if (mp.from == me) {
          i++;
          MailSupport.notify(ctx, player, listLine(db, mail, player, mp, i, true));
        }
      }
      MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
      return;
    }
    // the message list's complaints go to the target, as C passes it as the player
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, target);
    if (ms == null) {
      return;
    }
    long now = MailSupport.now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : mail.box(target.getDbRef().number())) {
      if (mp.from == me) {
        i++;
        if (MailSelection.matches(db, mp, ms, i, now)) {
          j++;
          String status = MailSupport.statusString(mp);
          String msg =
              MailComposing.exec(ctx, player, mail.message(mp.number), MailComposing.MESSAGE_FLAGS);
          MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
          MailSupport.notify(
              ctx,
              player,
              String.format(
                  Locale.ROOT,
                  "%-3d         From:  %-"
                      + MailSupport.NAME_WIDTH
                      + "s  At: %-25s  %s\r\n"
                      + "Fldr   : %-2d Status: %s\r\nSubject: %-65s",
                  i,
                  MailSupport.name(db, mp.from),
                  mp.time,
                  MailSupport.connectedFor(db, player, mp.from) ? " (Conn)" : "      ",
                  0,
                  status,
                  mp.subject));
          MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
          MailSupport.notify(ctx, player, msg);
          MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
        }
      }
    }
    if (j == 0) {
      MailSupport.notify(ctx, player, "MAIL: You don't have that many matching messages!");
    }
  }

  /** {@code do_mail_retract}: unread messages {@code player} sent to {@code name}. */
  static void retract(
      ExecutionContext ctx, Mail mail, MushObject player, String name, String msglist) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, player, name);
    if (target == null) {
      MailSupport.notify(ctx, player, "MAIL: No such player.");
      return;
    }
    MailSelection.Selector ms = MailSelection.parseMsglist(ctx, msglist, target);
    if (ms == null) {
      return;
    }
    int me = player.getDbRef().number();
    long now = MailSupport.now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : new ArrayList<>(mail.box(target.getDbRef().number()))) {
      if (mp.from == me) {
        i++;
        if (MailSelection.matches(db, mp, ms, i, now)) {
          j++;
          if (!mp.isRead()) {
            mail.remove(mp);
            MailSupport.notify(ctx, player, "MAIL: Mail retracted.");
          } else {
            MailSupport.notify(ctx, player, "MAIL: That message has been read.");
          }
        }
      }
    }
    if (j == 0) {
      MailSupport.notify(ctx, player, "MAIL: No matching messages.");
    }
  }

  /** {@code do_mail_purge}: the cleared messages go, in every folder. */
  static void purge(ExecutionContext ctx, Mail mail, MushObject player) {
    for (MailItem mp : new ArrayList<>(mail.box(player.getDbRef().number()))) {
      if (mp.has(Mail.M_CLEARED)) {
        mail.remove(mp);
      }
    }
    MailSupport.notify(ctx, player, "MAIL: Mailbox purged.");
  }

  /** {@code mail_fetch}: message {@code num} of the player's current folder, or null. */
  static MailItem fetch(Database db, Mail mail, MushObject player, int num) {
    int i = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == MailFolders.playerFolder(db, player)) {
        i++;
        if (i == num) {
          return mp;
        }
      }
    }
    return null;
  }

  /** {@code count_mail}'s three counts. */
  record MailCount(int read, int unread, int cleared) {}

  /** {@code count_mail}: read, unread and cleared messages in {@code folder}. */
  static MailCount count(Mail mail, MushObject player, int folder) {
    int rc = 0;
    int uc = 0;
    int cc = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == folder) {
        if (mp.isRead()) {
          rc++;
        } else {
          uc++;
        }
        if (mp.has(Mail.M_CLEARED)) {
          cc++;
        }
      }
    }
    return new MailCount(rc, uc, cc);
  }

  /** {@code check_mail}: how many messages {@code folder} has, and how many urgent unread ones. */
  static void checkMail(
      ExecutionContext ctx, Mail mail, MushObject player, int folder, boolean silent) {
    Database db = ctx.database();
    MailCount c = count(mail, player, folder);
    int gc = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == folder && !mp.isRead() && mp.has(Mail.M_URGENT)) {
        gc++;
      }
    }
    if (c.read() + c.unread() > 0) {
      MailSupport.notify(
          ctx,
          player,
          "MAIL: "
              + (c.read() + c.unread())
              + " messages in folder "
              + folder
              + " ["
              + MailFolders.folderName(db, player, folder)
              + "] ("
              + c.unread()
              + " unread, "
              + c.cleared()
              + " cleared).");
    } else if (!silent) {
      MailSupport.notify(ctx, player, "MAIL: You have no mail.");
    }
    if (gc > 0) {
      MailSupport.notify(
          ctx,
          player,
          "URGENT MAIL: You have "
              + gc
              + " urgent messages in folder "
              + folder
              + " ["
              + MailFolders.folderName(db, player, folder)
              + "].");
    }
  }
}
