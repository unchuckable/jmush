package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandSwitch;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;

/**
 * {@code mail.c}: {@code @mail}, {@code @malias} and the {@code -}/{@code ~} lead-ins, with {@code
 * command.c}'s table entries for them, plus what the hooks and functions share ({@code check_mail},
 * {@code do_mail_purge}, {@code mail_fetch}, ...). C's quirks are kept: a message's text is
 * evaluated when it is sent (and again by {@code /review}), a reply's or forward's target list is
 * the original message's, {@code /retract}'s and {@code /review}'s message-list errors go to the
 * mailbox's owner, a folder name is shown uppercased, and a recipient that turns out not to be a
 * player loses the message's text for everyone ({@code delete_mail_message}).
 */
final class MailCommands {

  // externs.h's @mail keys
  static final int MAIL_STATS = 1;
  static final int MAIL_DSTATS = 2;
  static final int MAIL_FSTATS = 3;
  static final int MAIL_DEBUG = 4;
  static final int MAIL_NUKE = 5;
  static final int MAIL_FOLDER = 6;
  static final int MAIL_LIST = 7;
  static final int MAIL_READ = 8;
  static final int MAIL_CLEAR = 9;
  static final int MAIL_UNCLEAR = 10;
  static final int MAIL_PURGE = 11;
  static final int MAIL_FILE = 12;
  static final int MAIL_TAG = 13;
  static final int MAIL_UNTAG = 14;
  static final int MAIL_FORWARD = 15;
  static final int MAIL_SEND = 16;
  static final int MAIL_EDIT = 17;
  static final int MAIL_URGENT = 18;
  static final int MAIL_ALIAS = 19;
  static final int MAIL_ALIST = 20;
  static final int MAIL_PROOF = 21;
  static final int MAIL_ABORT = 22;
  static final int MAIL_QUICK = 23;
  static final int MAIL_REVIEW = 24;
  static final int MAIL_RETRACT = 25;
  static final int MAIL_CC = 26;
  static final int MAIL_SAFE = 27;
  static final int MAIL_REPLY = 28;
  static final int MAIL_REPLYALL = 29;
  static final int MAIL_QUOTE = 0x100;

  // and @malias's
  static final int MALIAS_DESC = 1;
  static final int MALIAS_CHOWN = 2;
  static final int MALIAS_ADD = 3;
  static final int MALIAS_REMOVE = 4;
  static final int MALIAS_DELETE = 5;
  static final int MALIAS_RENAME = 6;
  static final int MALIAS_LIST = 8;
  static final int MALIAS_STATUS = 9;

  private static final int PERMS = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST;

  private MailCommands() {
    // command provider, do not instantiate
  }

  /** {@code do_mail}. */
  @MushCommand(
      name = "@mail",
      perms = PERMS,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "abort", minLength = 1, perms = PERMS, key = MAIL_ABORT),
        @CommandSwitch(name = "alias", minLength = 4, perms = PERMS, key = MAIL_ALIAS),
        @CommandSwitch(name = "alist", minLength = 2, perms = PERMS, key = MAIL_ALIST),
        @CommandSwitch(name = "cc", minLength = 2, perms = PERMS, key = MAIL_CC),
        @CommandSwitch(name = "clear", minLength = 1, perms = PERMS, key = MAIL_CLEAR),
        @CommandSwitch(name = "debug", minLength = 1, perms = PERMS, key = MAIL_DEBUG),
        @CommandSwitch(name = "dstats", minLength = 2, perms = PERMS, key = MAIL_DSTATS),
        @CommandSwitch(name = "edit", minLength = 2, perms = PERMS, key = MAIL_EDIT),
        @CommandSwitch(name = "file", minLength = 2, perms = PERMS, key = MAIL_FILE),
        @CommandSwitch(name = "folder", minLength = 3, perms = PERMS, key = MAIL_FOLDER),
        @CommandSwitch(name = "forward", minLength = 2, perms = PERMS, key = MAIL_FORWARD),
        @CommandSwitch(name = "fstats", minLength = 2, perms = PERMS, key = MAIL_FSTATS),
        @CommandSwitch(name = "fwd", minLength = 2, perms = PERMS, key = MAIL_FORWARD),
        @CommandSwitch(name = "list", minLength = 1, perms = PERMS, key = MAIL_LIST),
        @CommandSwitch(name = "nuke", minLength = 1, perms = PERMS, key = MAIL_NUKE),
        @CommandSwitch(name = "proof", minLength = 2, perms = PERMS, key = MAIL_PROOF),
        @CommandSwitch(name = "purge", minLength = 1, perms = PERMS, key = MAIL_PURGE),
        @CommandSwitch(name = "quick", minLength = 1, perms = PERMS, key = MAIL_QUICK),
        @CommandSwitch(
            name = "quote",
            minLength = 3,
            perms = PERMS,
            key = MAIL_QUOTE,
            multiple = true),
        @CommandSwitch(name = "read", minLength = 1, perms = PERMS, key = MAIL_READ),
        @CommandSwitch(name = "reply", minLength = 3, perms = PERMS, key = MAIL_REPLY),
        @CommandSwitch(name = "replyall", minLength = 6, perms = PERMS, key = MAIL_REPLYALL),
        @CommandSwitch(name = "retract", minLength = 3, perms = PERMS, key = MAIL_RETRACT),
        @CommandSwitch(name = "review", minLength = 3, perms = PERMS, key = MAIL_REVIEW),
        @CommandSwitch(name = "safe", minLength = 2, perms = PERMS, key = MAIL_SAFE),
        @CommandSwitch(name = "send", minLength = 0, perms = PERMS, key = MAIL_SEND),
        @CommandSwitch(name = "stats", minLength = 2, perms = PERMS, key = MAIL_STATS),
        @CommandSwitch(name = "tag", minLength = 1, perms = PERMS, key = MAIL_TAG),
        @CommandSwitch(name = "unclear", minLength = 1, perms = PERMS, key = MAIL_UNCLEAR),
        @CommandSwitch(name = "untag", minLength = 3, perms = PERMS, key = MAIL_UNTAG),
        @CommandSwitch(name = "urgent", minLength = 2, perms = PERMS, key = MAIL_URGENT)
      })
  static void mail(ExecutionContext ctx, MushObject player, int key, String arg1, String arg2) {
    Mail mail = Mail.of(ctx.database());
    if (!mail.enabled) {
      MailSupport.notify(ctx, player, "Mailer is disabled.");
      return;
    }
    switch (key & ~MAIL_QUOTE) {
      case 0 -> stub(ctx, mail, player, arg1, arg2);
      case MAIL_STATS -> MailAdmin.stats(ctx, mail, player, arg1, MailAdmin.StatsDetail.COUNTS);
      case MAIL_DSTATS -> MailAdmin.stats(ctx, mail, player, arg1, MailAdmin.StatsDetail.STATES);
      case MAIL_FSTATS -> MailAdmin.stats(ctx, mail, player, arg1, MailAdmin.StatsDetail.SIZES);
      case MAIL_DEBUG -> MailAdmin.debug(ctx, mail, player, arg1, arg2);
      case MAIL_NUKE -> MailAdmin.nuke(ctx, mail, player);
      case MAIL_FOLDER -> MailFolders.changeFolder(ctx, mail, player, arg1, arg2);
      case MAIL_LIST -> MailReading.list(ctx, mail, player, arg1, false);
      case MAIL_READ -> MailReading.read(ctx, mail, player, arg1);
      case MAIL_CLEAR -> MailReading.flags(ctx, mail, player, arg1, Mail.M_CLEARED, false);
      case MAIL_UNCLEAR -> MailReading.flags(ctx, mail, player, arg1, Mail.M_CLEARED, true);
      case MAIL_PURGE -> MailReading.purge(ctx, mail, player);
      case MAIL_FILE -> MailReading.file(ctx, mail, player, arg1, arg2);
      case MAIL_TAG -> MailReading.flags(ctx, mail, player, arg1, Mail.M_TAG, false);
      case MAIL_UNTAG -> MailReading.flags(ctx, mail, player, arg1, Mail.M_TAG, true);
      case MAIL_FORWARD -> MailComposing.forward(ctx, mail, player, arg1, arg2);
      case MAIL_REPLY -> MailComposing.reply(ctx, mail, player, arg1, false, key);
      case MAIL_REPLYALL -> MailComposing.reply(ctx, mail, player, arg1, true, key);
      case MAIL_SEND -> MailComposing.expmailStop(ctx, mail, player, 0);
      case MAIL_EDIT -> MailComposing.editMessage(ctx, player, arg1, arg2);
      case MAIL_URGENT -> MailComposing.expmailStop(ctx, mail, player, Mail.M_URGENT);
      case MAIL_ALIAS -> MailAliases.create(ctx, mail, player, arg1, arg2);
      case MAIL_ALIST -> MailAliases.listAll(ctx, mail, player);
      case MAIL_PROOF -> MailComposing.proof(ctx, mail, player);
      case MAIL_ABORT -> {
        player.removeFlag(Flag.PLAYER_MAILS);
        MailSupport.notify(ctx, player, "MAIL: Message aborted.");
      }
      case MAIL_QUICK -> MailComposing.quick(ctx, mail, player, arg1, arg2);
      case MAIL_REVIEW -> MailReading.review(ctx, mail, player, arg1, arg2);
      case MAIL_RETRACT -> MailReading.retract(ctx, mail, player, arg1, arg2);
      case MAIL_CC -> MailComposing.cc(ctx, mail, player, arg1);
      case MAIL_SAFE -> MailReading.flags(ctx, mail, player, arg1, Mail.M_SAFE, false);
      default -> {
        // C's switch has no default: nothing happens
      }
    }
  }

  /** {@code do_malias}. */
  @MushCommand(
      name = "@malias",
      perms = PERMS,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "desc", minLength = 1, perms = PERMS, key = MALIAS_DESC),
        @CommandSwitch(name = "chown", minLength = 1, perms = PERMS, key = MALIAS_CHOWN),
        @CommandSwitch(name = "add", minLength = 1, perms = PERMS, key = MALIAS_ADD),
        @CommandSwitch(name = "remove", minLength = 1, perms = PERMS, key = MALIAS_REMOVE),
        @CommandSwitch(name = "delete", minLength = 1, perms = PERMS, key = MALIAS_DELETE),
        @CommandSwitch(name = "rename", minLength = 1, perms = PERMS, key = MALIAS_RENAME),
        @CommandSwitch(name = "list", minLength = 1, perms = PERMS, key = MALIAS_LIST),
        @CommandSwitch(name = "status", minLength = 1, perms = PERMS, key = MALIAS_STATUS)
      })
  static void malias(ExecutionContext ctx, MushObject player, int key, String arg1, String arg2) {
    Mail mail = Mail.of(ctx.database());
    if (!mail.enabled) {
      MailSupport.notify(ctx, player, "Mailer is disabled.");
      return;
    }
    switch (key) {
      case 0 -> {
        // do_malias_switch
        if (arg2.isEmpty() && !arg1.isEmpty()) {
          MailAliases.list(ctx, mail, player, arg1);
        } else if (arg1.isEmpty() && arg2.isEmpty()) {
          MailAliases.listAll(ctx, mail, player);
        } else {
          MailAliases.create(ctx, mail, player, arg1, arg2);
        }
      }
      case MALIAS_DESC -> MailAliases.describe(ctx, mail, player, arg1, arg2);
      case MALIAS_CHOWN -> MailAliases.chown(ctx, mail, player, arg1, arg2);
      case MALIAS_ADD -> MailAliases.add(ctx, mail, player, arg1, arg2);
      case MALIAS_REMOVE -> MailAliases.remove(ctx, mail, player, arg1, arg2);
      case MALIAS_DELETE -> MailAliases.delete(ctx, mail, player, arg1);
      case MALIAS_RENAME -> MailAliases.rename(ctx, mail, player, arg1, arg2);
      case MALIAS_LIST -> MailAliases.adminList(ctx, mail, player);
      case MALIAS_STATUS -> {
        if (!MailAdmin.expMail(ctx.database(), player)) {
          MailSupport.notify(ctx, player, "MAIL: Permission denied.");
        } else {
          MailSupport.notify(
              ctx, player, "MAIL: Number of mail aliases defined: " + mail.aliases.size());
          MailSupport.notify(ctx, player, "MAIL: Allocated slots " + mail.aliasSlots);
        }
      }
      default -> {
        // key 7 is empty in C
      }
    }
  }

  /** {@code do_postpend}: {@code -text} adds to the message in progress; {@code --} sends it. */
  @MushCommand(
      name = "-",
      perms = PERMS | CommandAccess.DARK,
      callSequence = CallSequence.ONE_ARG | CallSequence.LEADIN)
  static void postpend(ExecutionContext ctx, MushObject player, String text) {
    Mail mail = Mail.of(ctx.database());
    if (text.length() == 2 && text.charAt(1) == '-') {
      MailComposing.expmailStop(ctx, mail, player, 0);
      return;
    }
    pend(ctx, player, text, false);
  }

  /** {@code do_prepend}: {@code ~text} puts text before the message in progress. */
  @MushCommand(
      name = "~",
      perms = PERMS | CommandAccess.DARK,
      callSequence = CallSequence.ONE_ARG | CallSequence.LEADIN)
  static void prepend(ExecutionContext ctx, MushObject player, String text) {
    pend(ctx, player, text, true);
  }

  private static void pend(ExecutionContext ctx, MushObject player, String text, boolean before) {
    if (!player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: No message in progress.");
      return;
    }
    String added = text.isEmpty() ? "" : text.substring(1);
    String old = AttributeAccess.get(player, BuiltinAttributes.MAILMSG).text();
    if (!old.isEmpty()) {
      StringBuilder buf = new StringBuilder();
      Lbuf.appendSafeStr(buf, before ? added : old);
      Lbuf.appendTruncating(buf, " ");
      Lbuf.appendSafeStr(buf, before ? old : added);
      player.setAttribute(BuiltinAttributes.MAILMSG, buf.toString());
    } else {
      player.setAttribute(BuiltinAttributes.MAILMSG, added);
    }
    AttributeValue now = player.getAttribute(BuiltinAttributes.MAILMSG);
    MailSupport.notify(
        ctx,
        player,
        (now == null ? 0 : now.text().length())
            + "/"
            + Lbuf.SIZE
            + " characters "
            + (before ? "prepended." : "added."));
  }

  /** {@code do_mail_stub}. */
  private static void stub(
      ExecutionContext ctx, Mail mail, MushObject player, String arg1, String arg2) {
    if (player.getType() != ObjectType.PLAYER) {
      MailSupport.notify(ctx, player, "MAIL: Only players may send and receive mail.");
      return;
    }
    if (arg1.isEmpty()) {
      if (!arg2.isEmpty()) {
        MailSupport.notify(ctx, player, "MAIL: Invalid mail command.");
        return;
      }
      MailReading.list(ctx, mail, player, arg1, true);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "purge")) {
      MailReading.purge(ctx, mail, player);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "clear")) {
      MailReading.flags(ctx, mail, player, arg2, Mail.M_CLEARED, false);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "unclear")) {
      MailReading.flags(ctx, mail, player, arg2, Mail.M_CLEARED, true);
      return;
    }
    if (!arg2.isEmpty()) {
      MailComposing.expmailStart(ctx, mail, player, arg1, arg2);
    } else if (CLocale.isDigit(arg1.charAt(0)) && arg1.indexOf('-') < 0) {
      MailReading.read(ctx, mail, player, arg1);
    } else {
      MailReading.list(ctx, mail, player, arg1, true);
    }
  }
}
