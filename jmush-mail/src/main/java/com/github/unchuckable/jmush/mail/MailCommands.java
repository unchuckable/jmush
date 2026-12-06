package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandSwitch;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import com.github.unchuckable.jmush.mushcode.Verbs;
import com.github.unchuckable.jmush.mushcode.functions.builtin.TimeFunctions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;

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

  static final String DASH_LINE =
      "---------------------------------------------------------------------------";

  private static final int PERMS = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST;

  // PLAYER_NAME_LIMIT - 6, the width of a sender's name
  private static final int NAME_WIDTH = 16;

  // FOLDER_NAME_LEN (MBUF_SIZE)
  private static final int FOLDER_NAME_LEN = 400;

  private static final String DASHES = "--------------------------------";

  // EV_STRIP | EV_FCHECK | EV_EVAL: a signature
  private static final EvalFlags SIGNATURE_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  // EV_EVAL | EV_FCHECK | EV_NO_COMPRESS: a message's text
  private static final EvalFlags MESSAGE_FLAGS = EvalFlags.DEFAULT.withSpaceCompression(false);

  private static final Set<AttributeFlag> FOLDERS_FLAGS =
      EnumSet.of(
          AttributeFlag.MDARK, AttributeFlag.WIZARD, AttributeFlag.NOPROG, AttributeFlag.LOCK);

  private MailCommands() {
    // command provider, do not instantiate
  }

  /** C's {@code struct mail_selector}. */
  private record Selector(int low, int high, int flags, int player, int days, int dayComp) {}

  // ---------------------------------------------------------------- the commands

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
      notify(ctx, player, "Mailer is disabled.");
      return;
    }
    switch (key & ~MAIL_QUOTE) {
      case 0 -> stub(ctx, mail, player, arg1, arg2);
      case MAIL_STATS -> stats(ctx, mail, player, arg1, 0);
      case MAIL_DSTATS -> stats(ctx, mail, player, arg1, 1);
      case MAIL_FSTATS -> stats(ctx, mail, player, arg1, 2);
      case MAIL_DEBUG -> debug(ctx, mail, player, arg1, arg2);
      case MAIL_NUKE -> nuke(ctx, mail, player);
      case MAIL_FOLDER -> changeFolder(ctx, mail, player, arg1, arg2);
      case MAIL_LIST -> list(ctx, mail, player, arg1, false);
      case MAIL_READ -> read(ctx, mail, player, arg1);
      case MAIL_CLEAR -> flags(ctx, mail, player, arg1, Mail.M_CLEARED, false);
      case MAIL_UNCLEAR -> flags(ctx, mail, player, arg1, Mail.M_CLEARED, true);
      case MAIL_PURGE -> purge(ctx, mail, player);
      case MAIL_FILE -> file(ctx, mail, player, arg1, arg2);
      case MAIL_TAG -> flags(ctx, mail, player, arg1, Mail.M_TAG, false);
      case MAIL_UNTAG -> flags(ctx, mail, player, arg1, Mail.M_TAG, true);
      case MAIL_FORWARD -> forward(ctx, mail, player, arg1, arg2);
      case MAIL_REPLY -> reply(ctx, mail, player, arg1, false, key);
      case MAIL_REPLYALL -> reply(ctx, mail, player, arg1, true, key);
      case MAIL_SEND -> expmailStop(ctx, mail, player, 0);
      case MAIL_EDIT -> editMessage(ctx, player, arg1, arg2);
      case MAIL_URGENT -> expmailStop(ctx, mail, player, Mail.M_URGENT);
      case MAIL_ALIAS -> aliasCreate(ctx, mail, player, arg1, arg2);
      case MAIL_ALIST -> aliasListAll(ctx, mail, player);
      case MAIL_PROOF -> proof(ctx, mail, player);
      case MAIL_ABORT -> {
        player.removeFlag(Flag.PLAYER_MAILS);
        notify(ctx, player, "MAIL: Message aborted.");
      }
      case MAIL_QUICK -> quick(ctx, mail, player, arg1, arg2);
      case MAIL_REVIEW -> review(ctx, mail, player, arg1, arg2);
      case MAIL_RETRACT -> retract(ctx, mail, player, arg1, arg2);
      case MAIL_CC -> cc(ctx, mail, player, arg1);
      case MAIL_SAFE -> flags(ctx, mail, player, arg1, Mail.M_SAFE, false);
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
      notify(ctx, player, "Mailer is disabled.");
      return;
    }
    switch (key) {
      case 0 -> {
        // do_malias_switch
        if (arg2.isEmpty() && !arg1.isEmpty()) {
          aliasList(ctx, mail, player, arg1);
        } else if (arg1.isEmpty() && arg2.isEmpty()) {
          aliasListAll(ctx, mail, player);
        } else {
          aliasCreate(ctx, mail, player, arg1, arg2);
        }
      }
      case MALIAS_DESC -> aliasDesc(ctx, mail, player, arg1, arg2);
      case MALIAS_CHOWN -> aliasChown(ctx, mail, player, arg1, arg2);
      case MALIAS_ADD -> aliasAdd(ctx, mail, player, arg1, arg2);
      case MALIAS_REMOVE -> aliasRemove(ctx, mail, player, arg1, arg2);
      case MALIAS_DELETE -> aliasDelete(ctx, mail, player, arg1);
      case MALIAS_RENAME -> aliasRename(ctx, mail, player, arg1, arg2);
      case MALIAS_LIST -> aliasAdminList(ctx, mail, player);
      case MALIAS_STATUS -> {
        if (!expMail(ctx.database(), player)) {
          notify(ctx, player, "MAIL: Permission denied.");
        } else {
          notify(ctx, player, "MAIL: Number of mail aliases defined: " + mail.aliases.size());
          notify(ctx, player, "MAIL: Allocated slots " + mail.aliasSlots);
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
      expmailStop(ctx, mail, player, 0);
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
      notify(ctx, player, "MAIL: No message in progress.");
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
    notify(
        ctx,
        player,
        (now == null ? 0 : now.text().length())
            + "/"
            + Lbuf.SIZE
            + " characters "
            + (before ? "prepended." : "added."));
  }

  // ---------------------------------------------------------------- @mail without a switch

  /** {@code do_mail_stub}. */
  private static void stub(
      ExecutionContext ctx, Mail mail, MushObject player, String arg1, String arg2) {
    if (player.getType() != ObjectType.PLAYER) {
      notify(ctx, player, "MAIL: Only players may send and receive mail.");
      return;
    }
    if (arg1.isEmpty()) {
      if (!arg2.isEmpty()) {
        notify(ctx, player, "MAIL: Invalid mail command.");
        return;
      }
      list(ctx, mail, player, arg1, true);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "purge")) {
      purge(ctx, mail, player);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "clear")) {
      flags(ctx, mail, player, arg2, Mail.M_CLEARED, false);
      return;
    }
    if (CLocale.equalsIgnoreCase(arg1, "unclear")) {
      flags(ctx, mail, player, arg2, Mail.M_CLEARED, true);
      return;
    }
    if (!arg2.isEmpty()) {
      expmailStart(ctx, mail, player, arg1, arg2);
    } else if (CLocale.isDigit(arg1.charAt(0)) && arg1.indexOf('-') < 0) {
      read(ctx, mail, player, arg1);
    } else {
      list(ctx, mail, player, arg1, true);
    }
  }

  // ---------------------------------------------------------------- folders

  /** {@code do_mail_change_folder}. */
  private static void changeFolder(
      ExecutionContext ctx, Mail mail, MushObject player, String fld, String newname) {
    Database db = ctx.database();
    if (fld.isEmpty()) {
      for (int f = Mail.MAX_FOLDERS; f >= 0; f--) {
        checkMail(ctx, mail, player, f, true);
      }
      int current = playerFolder(db, player);
      notify(
          ctx,
          player,
          "MAIL: Current folder is " + current + " [" + folderName(db, player, current) + "].");
      return;
    }
    int folder = parseFolder(db, player, fld);
    if (folder < 0) {
      notify(ctx, player, "MAIL: What folder is that?");
      return;
    }
    if (!newname.isEmpty()) {
      if (newname.length() > FOLDER_NAME_LEN) {
        notify(ctx, player, "MAIL: Folder name too long");
        return;
      }
      for (int i = 0; i < newname.length(); i++) {
        if (!CLocale.isAlnum(newname.charAt(i))) {
          notify(ctx, player, "MAIL: Illegal folder name");
          return;
        }
      }
      // add_folder_name upcases the caller's buffer, so the message shows it uppercased
      String upper = CLocale.toUpper(newname);
      addFolderName(db, player, folder, upper);
      notify(ctx, player, "MAIL: Folder " + folder + " now named '" + upper + "'");
    } else {
      setPlayerFolder(player, folder);
      notify(
          ctx,
          player,
          "MAIL: Current folder set to " + folder + " [" + folderName(db, player, folder) + "].");
    }
  }

  /** {@code player_folder}: the current folder, set to 0 (on the reader's owner) if unset. */
  static int playerFolder(Database db, MushObject player) {
    AttributeAccess.Resolved r =
        AttributeAccess.getInherited(db, player, BuiltinAttributes.MAILCURF);
    if (r.text().isEmpty()) {
      // atr_pget overwrote C's player with the attribute's owner
      MushObject owner = db.get(r.owner());
      setPlayerFolder(owner == null ? player : owner, 0);
      return 0;
    }
    return CNumbers.atoi(r.text());
  }

  /** {@code set_player_folder}: {@code Mailcurf}, owned by God, with the attribute's flags. */
  private static void setPlayerFolder(MushObject player, int folder) {
    AttributeDefinition curf = BuiltinAttributes.MAILCURF;
    player.setAttribute(
        curf,
        AttributeValue.builder()
            .text(Integer.toString(folder))
            .setterOwner(Database.GOD)
            .objectOwner(player.getOwner())
            .flags(curf.flags())
            .build());
  }

  /** {@code parse_folder}: a number from 0 to 15 or a folder's name; -1 if neither. */
  private static int parseFolder(Database db, MushObject player, String text) {
    if (text.isEmpty()) {
      return -1;
    }
    if (CLocale.isDigit(text.charAt(0))) {
      int f = CNumbers.atoi(text);
      return f < 0 || f > Mail.MAX_FOLDERS ? -1 : f;
    }
    return folderNumber(player, text);
  }

  /** {@code get_folder_number}: {@code :NAME:} in {@code Mailfolders}, and the number after it. */
  private static int folderNumber(MushObject player, String name) {
    String folders = AttributeAccess.get(player, BuiltinAttributes.MAILFOLDERS).text();
    if (folders.isEmpty()) {
      return -1;
    }
    int at = folders.indexOf(":" + CLocale.toUpper(name) + ":");
    if (at < 0) {
      return -1;
    }
    return CNumbers.atoi(folders, at + 2 + name.length(), folders.length());
  }

  /** {@code get_folder_name}: the name {@code Mailfolders} gives folder {@code fld}. */
  static String folderName(Database db, MushObject player, int fld) {
    String folders = AttributeAccess.get(player, BuiltinAttributes.MAILFOLDERS).text();
    if (folders.isEmpty()) {
      return "unnamed";
    }
    String pat = fld + ":";
    int old = stringMatchAt(db.text(), folders, pat);
    if (old < 0) {
      return "unnamed";
    }
    int start = old + pat.length();
    int end = folders.indexOf(':', start);
    return folders.substring(start, end < 0 ? folders.length() : end);
  }

  /**
   * {@code add_folder_name}: {@code fld:NAME:fld } into {@code Mailfolders}, replacing the old
   * entry for {@code fld} -- every copy of it, trailing space added again -- or added at the end.
   * C's {@code atr_get} there overwrites its player with the attribute's owner, so the result goes
   * to that object.
   */
  private static void addFolderName(Database db, MushObject player, int fld, String upperName) {
    String entry = fld + ":" + upperName + ":" + fld + " ";
    String pat = fld + ":";
    AttributeAccess.Resolved current = AttributeAccess.get(player, BuiltinAttributes.MAILFOLDERS);
    String str = current.text();
    MushObject target = db.get(current.owner());
    if (target == null) {
      target = player;
    }
    int old = str.isEmpty() ? -1 : stringMatchAt(db.text(), str, pat);
    String result;
    if (old >= 0 && old < str.length()) {
      int r = old;
      while (r < str.length() && !CLocale.isSpace(str.charAt(r))) {
        r++;
      }
      result = StringUtils.replaceString(str.substring(old, r), entry, str);
    } else {
      StringBuilder buf = new StringBuilder();
      Lbuf.appendSafeStr(buf, str);
      Lbuf.appendSafeStr(buf, entry);
      result = buf.toString();
    }
    target.setAttribute(
        BuiltinAttributes.MAILFOLDERS,
        AttributeValue.builder()
            .text(result)
            .setterOwner(target.getDbRef())
            .objectOwner(target.getOwner())
            .flags(FOLDERS_FLAGS)
            .build());
  }

  /** {@code string_match}'s position: where {@code sub} starts a word of {@code src}, or -1. */
  private static int stringMatchAt(TextRules text, String src, String sub) {
    if (sub.isEmpty()) {
      return -1;
    }
    int i = 0;
    int n = src.length();
    while (i < n) {
      if (NameMatching.stringPrefix(text, src, i, sub)) {
        return i;
      }
      while (i < n && text.isWordChar(src.charAt(i))) {
        i++;
      }
      while (i < n && !text.isWordChar(src.charAt(i))) {
        i++;
      }
    }
    return -1;
  }

  // ---------------------------------------------------------------- reading and listing

  /** {@code do_mail_flags}: tag, untag, clear, unclear or mark safe. */
  static void flags(
      ExecutionContext ctx,
      Mail mail,
      MushObject player,
      String msglist,
      int flag,
      boolean negate) {
    Database db = ctx.database();
    Selector ms = parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int folder = playerFolder(db, player);
    long now = now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if ((ms.flags() & Mail.M_ALL) != 0 || mp.folder() == folder) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          j++;
          if (negate) {
            mp.read &= ~flag;
          } else {
            mp.read |= flag;
          }
          switch (flag) {
            case Mail.M_TAG ->
                notify(ctx, player, "MAIL: Msg #" + i + (negate ? " untagged." : " tagged."));
            case Mail.M_CLEARED -> {
              if (!mp.isRead() && !negate) {
                notify(
                    ctx,
                    player,
                    "MAIL: Unread Msg #" + i + " cleared! Use @mail/unclear " + i + " to recover.");
              } else {
                notify(ctx, player, "MAIL: Msg #" + i + (negate ? " uncleared." : " cleared."));
              }
            }
            case Mail.M_SAFE -> notify(ctx, player, "MAIL: Msg #" + i + " marked safe.");
            default -> {}
          }
        }
      }
    }
    if (j == 0) {
      notify(ctx, player, "MAIL: You don't have any matching messages!");
    }
  }

  /** {@code do_mail_file}. */
  private static void file(
      ExecutionContext ctx, Mail mail, MushObject player, String msglist, String folder) {
    Database db = ctx.database();
    Selector ms = parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int foldernum = parseFolder(db, player, folder);
    if (foldernum == -1) {
      notify(ctx, player, "MAIL: Invalid folder specification");
      return;
    }
    int origfold = playerFolder(db, player);
    long now = now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if ((ms.flags() & Mail.M_ALL) != 0 || mp.folder() == origfold) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          j++;
          mp.read &= Mail.M_FMASK;
          mp.read |= foldernum << 8;
          notify(ctx, player, "MAIL: Msg " + i + " filed in folder " + foldernum);
        }
      }
    }
    if (j == 0) {
      notify(ctx, player, "MAIL: You don't have any matching messages!");
    }
  }

  /** {@code do_mail_read}. */
  private static void read(ExecutionContext ctx, Mail mail, MushObject player, String msglist) {
    Database db = ctx.database();
    Selector ms = parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int folder = playerFolder(db, player);
    long now = now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == folder) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          j++;
          String text = mail.message(mp.number);
          notify(ctx, player, DASH_LINE);
          notify(
              ctx,
              player,
              String.format(
                  Locale.ROOT,
                  "%-3d         From:  %-"
                      + NAME_WIDTH
                      + "s  At: %-25s  %s\r\n"
                      + "Fldr   : %-2d Status: %s\r\nTo     : %-65s\r\nSubject: %-65s",
                  i,
                  name(db, mp.from),
                  mp.time,
                  connectedFor(db, player, mp.from) ? " (Conn)" : "      ",
                  folder,
                  statusString(mp),
                  nameList(db, mp.tolist),
                  mp.subject));
          notify(ctx, player, DASH_LINE);
          notify(ctx, player, text);
          notify(ctx, player, DASH_LINE);
          mp.read |= Mail.M_ISREAD;
        }
      }
    }
    if (j == 0) {
      notify(ctx, player, "MAIL: You don't have that many matching messages!");
    }
  }

  /** {@code do_mail_list}: with {@code sub}, subjects; else times. */
  private static void list(
      ExecutionContext ctx, Mail mail, MushObject player, String msglist, boolean sub) {
    Database db = ctx.database();
    Selector ms = parseMsglist(ctx, msglist, player);
    if (ms == null) {
      return;
    }
    int folder = playerFolder(db, player);
    notify(
        ctx,
        player,
        "--------------------------"
            + (folder > 9 ? "" : "-")
            + "   MAIL: Folder "
            + folder
            + "   ----------------------------");
    long now = now(db);
    int i = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == folder) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          notify(ctx, player, listLine(db, mail, player, mp, i, sub));
        }
      }
    }
    notify(ctx, player, DASH_LINE);
  }

  private static String listLine(
      Database db, Mail mail, MushObject player, MailItem mp, int i, boolean sub) {
    int length = mail.message(mp.number).length();
    if (sub) {
      return String.format(
          Locale.ROOT,
          "[%s] %-3d (%4d) From: %-" + NAME_WIDTH + "s Sub: %.25s",
          statusChars(mp),
          i,
          length,
          name(db, mp.from),
          mp.subject);
    }
    return String.format(
        Locale.ROOT,
        "[%s] %-3d (%4d) From: %-" + NAME_WIDTH + "s At: %s %s",
        statusChars(mp),
        i,
        length,
        name(db, mp.from),
        listTime(mp.time),
        connectedFor(db, player, mp.from) ? "Conn" : " ");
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
  private static void review(
      ExecutionContext ctx, Mail mail, MushObject player, String name, String msglist) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, player, name);
    if (target == null) {
      notify(ctx, player, "MAIL: No such player.");
      return;
    }
    int me = player.getDbRef().number();
    if (msglist.isEmpty()) {
      String tname = target.getName();
      notify(
          ctx,
          player,
          dashes((63 - tname.length()) >> 1)
              + "   MAIL: "
              + tname
              + "   "
              + dashes((64 - tname.length()) >> 1));
      int i = 0;
      for (MailItem mp : mail.box(target.getDbRef().number())) {
        if (mp.from == me) {
          i++;
          notify(ctx, player, listLine(db, mail, player, mp, i, true));
        }
      }
      notify(ctx, player, DASH_LINE);
      return;
    }
    // the message list's complaints go to the target, as C passes it as the player
    Selector ms = parseMsglist(ctx, msglist, target);
    if (ms == null) {
      return;
    }
    long now = now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : mail.box(target.getDbRef().number())) {
      if (mp.from == me) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          j++;
          String status = statusString(mp);
          String msg = exec(ctx, player, mail.message(mp.number), MESSAGE_FLAGS);
          notify(ctx, player, DASH_LINE);
          notify(
              ctx,
              player,
              String.format(
                  Locale.ROOT,
                  "%-3d         From:  %-"
                      + NAME_WIDTH
                      + "s  At: %-25s  %s\r\n"
                      + "Fldr   : %-2d Status: %s\r\nSubject: %-65s",
                  i,
                  name(db, mp.from),
                  mp.time,
                  connectedFor(db, player, mp.from) ? " (Conn)" : "      ",
                  0,
                  status,
                  mp.subject));
          notify(ctx, player, DASH_LINE);
          notify(ctx, player, msg);
          notify(ctx, player, DASH_LINE);
        }
      }
    }
    if (j == 0) {
      notify(ctx, player, "MAIL: You don't have that many matching messages!");
    }
  }

  /** {@code %.*s} of the 32 dashes: a negative precision prints them all. */
  private static String dashes(int n) {
    return n < 0 ? DASHES : DASHES.substring(0, Math.min(n, DASHES.length()));
  }

  /** {@code do_mail_retract}: unread messages {@code player} sent to {@code name}. */
  private static void retract(
      ExecutionContext ctx, Mail mail, MushObject player, String name, String msglist) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, player, name);
    if (target == null) {
      notify(ctx, player, "MAIL: No such player.");
      return;
    }
    Selector ms = parseMsglist(ctx, msglist, target);
    if (ms == null) {
      return;
    }
    int me = player.getDbRef().number();
    long now = now(db);
    int i = 0;
    int j = 0;
    for (MailItem mp : new ArrayList<>(mail.box(target.getDbRef().number()))) {
      if (mp.from == me) {
        i++;
        if (matches(db, mp, ms, i, now)) {
          j++;
          if (!mp.isRead()) {
            mail.remove(mp);
            notify(ctx, player, "MAIL: Mail retracted.");
          } else {
            notify(ctx, player, "MAIL: That message has been read.");
          }
        }
      }
    }
    if (j == 0) {
      notify(ctx, player, "MAIL: No matching messages.");
    }
  }

  /** {@code do_mail_purge}: the cleared messages go, in every folder. */
  static void purge(ExecutionContext ctx, Mail mail, MushObject player) {
    for (MailItem mp : new ArrayList<>(mail.box(player.getDbRef().number()))) {
      if (mp.has(Mail.M_CLEARED)) {
        mail.remove(mp);
      }
    }
    notify(ctx, player, "MAIL: Mailbox purged.");
  }

  /** {@code mail_fetch}: message {@code num} of the player's current folder, or null. */
  static MailItem fetch(Database db, Mail mail, MushObject player, int num) {
    int i = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == playerFolder(db, player)) {
        i++;
        if (i == num) {
          return mp;
        }
      }
    }
    return null;
  }

  /** {@code count_mail}: read, unread and cleared messages in {@code folder}. */
  static int[] count(Mail mail, MushObject player, int folder) {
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
    return new int[] {rc, uc, cc};
  }

  /** {@code check_mail}: how many messages {@code folder} has, and how many urgent unread ones. */
  static void checkMail(
      ExecutionContext ctx, Mail mail, MushObject player, int folder, boolean silent) {
    Database db = ctx.database();
    int[] c = count(mail, player, folder);
    int gc = 0;
    for (MailItem mp : mail.box(player.getDbRef().number())) {
      if (mp.folder() == folder && !mp.isRead() && mp.has(Mail.M_URGENT)) {
        gc++;
      }
    }
    if (c[0] + c[1] > 0) {
      notify(
          ctx,
          player,
          "MAIL: "
              + (c[0] + c[1])
              + " messages in folder "
              + folder
              + " ["
              + folderName(db, player, folder)
              + "] ("
              + c[1]
              + " unread, "
              + c[2]
              + " cleared).");
    } else if (!silent) {
      notify(ctx, player, "MAIL: You have no mail.");
    }
    if (gc > 0) {
      notify(
          ctx,
          player,
          "URGENT MAIL: You have "
              + gc
              + " urgent messages in folder "
              + folder
              + " ["
              + folderName(db, player, folder)
              + "].");
    }
  }

  // ---------------------------------------------------------------- message lists

  /** {@code parse_msglist}: null (and the complaint to {@code player}) if it doesn't parse. */
  private static Selector parseMsglist(ExecutionContext ctx, String msglist, MushObject player) {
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
    notify(ctx, player, message);
    return null;
  }

  /** {@code mail_match}: message number {@code num} of a list against the selector. */
  private static boolean matches(Database db, MailItem mp, Selector ms, int num, long now) {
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
      OptionalLong sent = TimeFunctions.ctimeSeconds(db, mp.time);
      if (sent.isEmpty()) {
        return false;
      }
      long diffdays = (now - sent.getAsLong()) / 86400;
      return Integer.signum((int) diffdays - ms.days()) == ms.dayComp();
    }
    return true;
  }

  // ---------------------------------------------------------------- composing

  /** {@code do_expmail_start}: starts a message to {@code arg} about {@code subject}. */
  private static boolean expmailStart(
      ExecutionContext ctx, Mail mail, MushObject player, String arg, String subject) {
    if (arg.isEmpty()) {
      notify(ctx, player, "MAIL: I do not know whom you want to mail.");
      return false;
    }
    if (subject.isEmpty()) {
      notify(ctx, player, "MAIL: No subject.");
      return false;
    }
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: Mail message already in progress.");
      return false;
    }
    String tolist = numList(ctx, mail, player, arg);
    if (tolist == null) {
      return false;
    }
    player.setAttribute(BuiltinAttributes.MAILTO, tolist);
    player.setAttribute(BuiltinAttributes.MAILSUB, subject);
    player.setAttribute(BuiltinAttributes.MAILFLAGS, "0");
    player.clearAttribute(BuiltinAttributes.MAILMSG);
    player.addFlag(Flag.PLAYER_MAILS);
    notify(
        ctx, player, "MAIL: You are sending mail to '" + nameList(ctx.database(), tolist) + "'.");
    return true;
  }

  /** {@code do_mail_cc}: more recipients for the message in progress, before the others. */
  private static void cc(ExecutionContext ctx, Mail mail, MushObject player, String arg) {
    if (!player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: No mail message in progress.");
      return;
    }
    if (arg.isEmpty()) {
      notify(ctx, player, "MAIL: I do not know whom you want to mail.");
      return;
    }
    String tolist = numList(ctx, mail, player, arg);
    if (tolist == null) {
      return;
    }
    StringBuilder full = new StringBuilder();
    Lbuf.appendSafeStr(full, tolist);
    AttributeValue old = player.getAttribute(BuiltinAttributes.MAILTO);
    if (old != null) {
      Lbuf.appendTruncating(full, " ");
      Lbuf.appendSafeStr(full, old.text());
    }
    player.setAttribute(BuiltinAttributes.MAILTO, full.toString());
    notify(
        ctx,
        player,
        "MAIL: You are sending mail to '" + nameList(ctx.database(), full.toString()) + "'.");
  }

  /** {@code do_expmail_stop}: sends the message in progress, with {@code flags} added. */
  private static void expmailStop(ExecutionContext ctx, Mail mail, MushObject player, int flags) {
    String tolist = AttributeAccess.get(player, BuiltinAttributes.MAILTO).text();
    String msg = AttributeAccess.get(player, BuiltinAttributes.MAILMSG).text();
    String sub = AttributeAccess.get(player, BuiltinAttributes.MAILSUB).text();
    String mailflags = AttributeAccess.get(player, BuiltinAttributes.MAILFLAGS).text();
    if (tolist.isEmpty() || msg.isEmpty() || !player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: No such message to send.");
    } else {
      toList(ctx, mail, player, tolist, sub, msg, flags | CNumbers.atoi(mailflags), false);
    }
    player.removeFlag(Flag.PLAYER_MAILS);
  }

  /** {@code do_edit_msg}: replaces text in the message in progress. */
  private static void editMessage(ExecutionContext ctx, MushObject player, String from, String to) {
    if (!player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: No message in progress.");
      return;
    }
    AttributeValue old = player.getAttribute(BuiltinAttributes.MAILMSG);
    String text = old == null ? "" : old.text();
    String result = Lbuf.cap(StringUtils.replaceString(from, to, text));
    player.setAttribute(
        BuiltinAttributes.MAILMSG,
        old == null
            ? AttributeValue.of(result)
            : new AttributeValue(result, old.owner(), old.flags()));
    notify(ctx, player, "Text edited.");
  }

  /** {@code do_mail_proof}: shows the message in progress, evaluated. */
  private static void proof(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    String mailto = AttributeAccess.get(player, BuiltinAttributes.MAILTO).text();
    AttributeValue raw = player.getAttribute(BuiltinAttributes.MAILMSG);
    if (raw == null) {
      notify(ctx, player, "MAIL: No text.");
      return;
    }
    String msg = exec(ctx, player, raw.text(), EvalFlags.DEFAULT);
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      AttributeValue sub = player.getAttribute(BuiltinAttributes.MAILSUB);
      notify(ctx, player, DASH_LINE);
      notify(
          ctx,
          player,
          String.format(
              Locale.ROOT,
              "From:  %-" + NAME_WIDTH + "s  Subject: %-35s\nTo: %s",
              player.getName(),
              sub == null ? "(null)" : sub.text(),
              nameList(db, mailto)));
      notify(ctx, player, DASH_LINE);
      notify(ctx, player, msg);
      notify(ctx, player, DASH_LINE);
    } else {
      notify(ctx, player, "MAIL: No message in progress.");
    }
  }

  /** {@code do_mail_fwd}: starts a message carrying message {@code msg}'s text. */
  private static void forward(
      ExecutionContext ctx, Mail mail, MushObject player, String msg, String tolist) {
    Database db = ctx.database();
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: Mail message already in progress.");
      return;
    }
    if (msg.isEmpty()) {
      notify(ctx, player, "MAIL: No message list.");
      return;
    }
    if (tolist.isEmpty()) {
      notify(ctx, player, "MAIL: To whom should I forward?");
      return;
    }
    int num = CNumbers.atoi(msg);
    if (num == 0) {
      notify(ctx, player, "MAIL: I don't understand that message number.");
      return;
    }
    MailItem mp = fetch(db, mail, player, num);
    if (mp == null) {
      notify(ctx, player, "MAIL: You can't forward non-existent messages.");
      return;
    }
    if (expmailStart(
        ctx, mail, player, tolist, mp.subject + " (fwd from " + name(db, mp.from) + ")")) {
      player.setAttribute(BuiltinAttributes.MAILMSG, mail.message(mp.number));
      addMailFlags(player, Mail.M_FORWARD);
    }
  }

  private static void addMailFlags(MushObject player, int flag) {
    AttributeValue old = player.getAttribute(BuiltinAttributes.MAILFLAGS);
    int flags = old == null ? 0 : CNumbers.atoi(old.text());
    player.setAttribute(BuiltinAttributes.MAILFLAGS, Integer.toString(flags | flag));
  }

  /** {@code do_mail_reply}: starts a reply to the sender (and, with {@code all}, everyone). */
  private static void reply(
      ExecutionContext ctx, Mail mail, MushObject player, String msg, boolean all, int key) {
    Database db = ctx.database();
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: Mail message already in progress.");
      return;
    }
    if (msg.isEmpty()) {
      notify(ctx, player, "MAIL: No message list.");
      return;
    }
    int num = CNumbers.atoi(msg);
    if (num == 0) {
      notify(ctx, player, "MAIL: I don't understand that message number.");
      return;
    }
    MailItem mp = fetch(db, mail, player, num);
    if (mp == null) {
      notify(ctx, player, "MAIL: You can't reply to non-existent messages.");
      return;
    }
    String tolist;
    if (all) {
      StringBuilder names = new StringBuilder();
      for (String p : mp.tolist.split(" ")) {
        if (p.isEmpty()) {
          continue;
        }
        if (p.charAt(0) == '*') {
          Lbuf.appendSafeStr(names, p);
          Lbuf.appendSafeStr(names, " ");
        } else if (CNumbers.atoi(p) != mp.from) {
          Lbuf.appendTruncating(names, "\"");
          Lbuf.appendSafeStr(names, name(db, CNumbers.atoi(p)));
          Lbuf.appendTruncating(names, "\"");
          Lbuf.appendSafeStr(names, " ");
        }
      }
      Lbuf.appendTruncating(names, " ");
      Lbuf.appendTruncating(names, "\"");
      Lbuf.appendSafeStr(names, name(db, mp.from));
      Lbuf.appendTruncating(names, "\"");
      tolist = names.toString();
    } else {
      tolist = msg;
    }
    String subject = mp.subject.startsWith("Re:") ? mp.subject : "Re: " + mp.subject;
    if (expmailStart(ctx, mail, player, tolist, subject)) {
      if ((key & MAIL_QUOTE) != 0) {
        String from = name(db, mp.from);
        player.setAttribute(
            BuiltinAttributes.MAILMSG,
            "On "
                + mp.time
                + ", "
                + from
                + " wrote:\r\n\r\n"
                + mail.message(mp.number)
                + "\r\n\r\n********** End of included message from "
                + from
                + "\r\n");
      }
      addMailFlags(player, Mail.M_REPLY);
    }
  }

  /** {@code do_mail_quick}: {@code @mail/quick <players>/<subject>=<message>}. */
  private static void quick(
      ExecutionContext ctx, Mail mail, MushObject player, String arg1, String arg2) {
    if (arg1.isEmpty()) {
      notify(ctx, player, "MAIL: I don't know who you want to mail.");
      return;
    }
    if (arg2.isEmpty()) {
      notify(ctx, player, "MAIL: No message.");
      return;
    }
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      notify(ctx, player, "MAIL: Mail message already in progress.");
      return;
    }
    ParseTo parse = new ParseTo(arg1, ctx.database().config().spaceCompress());
    String to = parse.next('/', 0);
    if (parse.done()) {
      notify(ctx, player, "MAIL: No subject.");
      return;
    }
    String subject = parse.rest();
    toList(ctx, mail, player, numList(ctx, mail, player, to), subject, arg2, 0, false);
  }

  // ---------------------------------------------------------------- sending

  /**
   * C's recipient-list scan (in {@code make_numlist}, {@code mail_to_list} and {@code
   * do_malias_create}): space-separated words, a {@code "} quoting up to the next one -- including
   * C's handling of a quote inside a word, which drops the word's first character.
   */
  private static List<String> recipientTokens(String arg, int limit) {
    List<String> out = new ArrayList<>();
    int n = arg.length();
    int head = 0;
    while (head < n && out.size() < limit) {
      while (head < n && arg.charAt(head) == ' ') {
        head++;
      }
      int tail = head;
      while (tail < n && arg.charAt(tail) != ' ') {
        if (arg.charAt(tail) == '"') {
          head++;
          tail++;
          while (tail < n && arg.charAt(tail) != '"') {
            tail++;
          }
        }
        if (tail < n) {
          tail++;
        }
      }
      tail--;
      if (tail < 0 || tail >= n || arg.charAt(tail) != '"') {
        tail++;
      }
      out.add(head <= tail ? arg.substring(head, tail) : "");
      head = tail;
      if (head < n && arg.charAt(head) == '"') {
        head++;
      }
    }
    return out;
  }

  /**
   * {@code make_numlist}: the recipients as dbref numbers and {@code *alias}es (a number is a
   * message of the player's whose sender is meant); null, after a complaint, if one doesn't
   * resolve.
   */
  private static String numList(ExecutionContext ctx, Mail mail, MushObject player, String arg) {
    Database db = ctx.database();
    StringBuilder buf = new StringBuilder();
    for (String head : recipientTokens(arg, Integer.MAX_VALUE)) {
      int num = CNumbers.atoi(head);
      if (num != 0) {
        MailItem temp = fetch(db, mail, player, num);
        if (temp == null) {
          notify(ctx, player, "MAIL: You can't reply to nonexistent mail.");
          return null;
        }
        Lbuf.appendSafeStr(buf, temp.from + " ");
      } else if (head.startsWith("*")) {
        if (getAlias(db, mail, player, head) == null) {
          notify(ctx, player, "MAIL: Alias '" + head + "' does not exist.");
          return null;
        }
        Lbuf.appendSafeStr(buf, head);
        Lbuf.appendTruncating(buf, " ");
      } else {
        MushObject target = ObjectMatching.lookupPlayer(db, player, head);
        if (target == null) {
          notify(ctx, player, "MAIL: '" + head + "' does not exist.");
          return null;
        }
        Lbuf.appendSafeStr(buf, target.getDbRef().number() + " ");
      }
    }
    if (buf.isEmpty()) {
      notify(ctx, player, "MAIL: No players specified.");
      return null;
    }
    buf.setLength(buf.length() - 1);
    return buf.toString();
  }

  /** {@code make_namelist}: a recipient list's names, comma-separated. */
  static String nameList(Database db, String tolist) {
    StringBuilder names = new StringBuilder();
    for (String p : tolist.split(" ")) {
      if (p.isEmpty()) {
        continue;
      }
      Lbuf.appendSafeStr(names, p.charAt(0) == '*' ? p : name(db, CNumbers.atoi(p)));
      Lbuf.appendSafeStr(names, ", ");
    }
    if (names.length() >= 2) {
      names.setLength(names.length() - 2);
    }
    return names.toString();
  }

  /**
   * {@code mail_to_list}: stores the message (signature and all, evaluated now) and sends it to
   * every recipient of {@code list}; an unknown alias stops the sending there.
   */
  private static void toList(
      ExecutionContext ctx,
      Mail mail,
      MushObject player,
      String list,
      String subject,
      String message,
      int flags,
      boolean silent) {
    if (list == null || list.isEmpty()) {
      return;
    }
    Database db = ctx.database();
    String tolist = list;
    int number = addMailMessage(ctx, mail, player, message);
    for (String head : recipientTokens(list, Integer.MAX_VALUE)) {
      if (head.startsWith("*")) {
        if (getAlias(db, mail, player, head) == null) {
          return;
        }
        aliasSend(ctx, mail, player, head, tolist, subject, number, flags, silent);
      } else {
        int target = CNumbers.atoi(head);
        if (target != DbRef.NOTHING.number()) {
          send(ctx, mail, player, target, tolist, subject, number, flags, silent);
        }
      }
    }
  }

  /**
   * {@code add_mail_message}: the message evaluated by its sender (spaces kept), a space and the
   * sender's evaluated {@code @signature}, into the store.
   */
  private static int addMailMessage(
      ExecutionContext ctx, Mail mail, MushObject player, String message) {
    String signature = AttributeAccess.get(player, BuiltinAttributes.SIGNATURE).text();
    String sig = exec(ctx, player, signature, SIGNATURE_FLAGS);
    String msg = exec(ctx, player, message, MESSAGE_FLAGS);
    return mail.addMessage(msg + " " + sig);
  }

  /** {@code exec(player, player, flags, text)}. */
  private static String exec(
      ExecutionContext ctx, MushObject player, String text, EvalFlags flags) {
    if (text.isEmpty()) {
      return "";
    }
    ExecutionContext frame = ctx.withFrame(player, player, List.of());
    return ctx.parser().evaluate(frame, text, flags).asString();
  }

  /**
   * {@code send_mail}: delivers message {@code number} to {@code target} (a player only: anything
   * else drops a reference to the text), tells both, and runs {@code did_it} with the target's
   * {@code @mailsucc} and {@code @amail}.
   */
  private static void send(
      ExecutionContext ctx,
      Mail mail,
      MushObject player,
      int target,
      String tolist,
      String subject,
      int number,
      int flags,
      boolean silent) {
    Database db = ctx.database();
    MushObject to = target < 0 ? null : db.get(target);
    if (to == null || to.getType() != ObjectType.PLAYER) {
      notify(ctx, player, "MAIL: You cannot send mail to non-existent people.");
      mail.deleteMessage(number);
      return;
    }
    String time = CTime.ctime(db.clock().instant(), db.clock().getZone());
    mail.addCount(number);
    mail.deliver(
        new MailItem(
            target,
            player.getDbRef().number(),
            number,
            tolist,
            time,
            subject,
            flags & Mail.M_FMASK));
    if (!silent) {
      notify(ctx, player, "MAIL: You sent your message to " + to.getName() + ".");
    }
    notify(ctx, to, "MAIL: You have a new message from " + player.getName() + ".");
    Verbs.perform(
        ctx, player, to, BuiltinAttributes.MAIL, null, null, null, BuiltinAttributes.AMAIL);
  }

  // ---------------------------------------------------------------- administration

  /** {@code do_mail_nuke}: God empties every mailbox. */
  private static void nuke(ExecutionContext ctx, Mail mail, MushObject player) {
    if (!AttributeAccess.isGod(player)) {
      notify(ctx, player, "The postal service issues a warrant for your arrest.");
      return;
    }
    for (MailItem mp : mail.allCopy()) {
      mail.remove(mp);
    }
    notify(ctx, player, "You annihilate the post office. All messages cleared.");
  }

  /** {@code do_mail_debug}: {@code clear}, {@code sanity} or {@code fix}. */
  private static void debug(
      ExecutionContext ctx, Mail mail, MushObject player, String action, String victim) {
    Database db = ctx.database();
    if (!AttributeAccess.isWizard(db, player)) {
      notify(ctx, player, "Go get some bugspray.");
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
        notify(ctx, player, victim + ": no such player.");
        return;
      }
      flags(ctx, mail, target, "", Mail.M_CLEARED, false);
      purge(ctx, mail, target);
      notify(ctx, player, "Mail cleared for " + target.getName() + "(" + target.getDbRef() + ").");
    } else if (NameMatching.stringPrefix(text, "sanity", 0, action)) {
      for (MailItem mp : mail.all()) {
        MushObject to = db.get(mp.to);
        if (!MushObject.isGood(to)) {
          notify(ctx, player, "Bad object #" + mp.to + " has mail.");
        } else if (to.getType() != ObjectType.PLAYER) {
          notify(ctx, player, to.getName() + "(#" + mp.to + ") has mail but is not a player.");
        }
      }
      notify(ctx, player, "Mail sanity check completed.");
    } else if (NameMatching.stringPrefix(text, "fix", 0, action)) {
      for (MailItem mp : mail.allCopy()) {
        MushObject to = db.get(mp.to);
        if (!MushObject.isGood(to) || to.getType() != ObjectType.PLAYER) {
          notify(ctx, player, "Fixing mail for #" + mp.to + ".");
          mail.remove(mp);
        }
      }
      notify(ctx, player, "Mail sanity fix completed.");
    } else {
      notify(ctx, player, "That is not a debugging option.");
    }
  }

  /** {@code do_mail_stats}: {@code full} 0 counts, 1 by state, 2 with characters. */
  private static void stats(
      ExecutionContext ctx, Mail mail, MushObject player, String name, int full) {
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
      notify(ctx, player, name + ": No such player.");
      return;
    }
    if (!AttributeAccess.isWizard(db, player) && target != player) {
      notify(ctx, player, "The post office protects privacy!");
      return;
    }
    int cost = db.config().searchCost();
    if (!Money.payFor(db, player, cost)) {
      notify(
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
      if (full == 0) {
        int count = 0;
        for (MailItem mp : mail.all()) {
          count++;
        }
        notify(ctx, player, "There are " + count + " messages in the mail spool.");
      } else if (full == 1) {
        for (MailItem mp : mail.all()) {
          if (mp.has(Mail.M_CLEARED)) {
            fc++;
          } else if (mp.isRead()) {
            fr++;
          } else {
            fu++;
          }
        }
        notify(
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
        notify(
            ctx,
            player,
            "MAIL: There are "
                + fr
                + " old msgs in the mail spool, totalling "
                + fchars
                + " characters.");
        notify(
            ctx,
            player,
            "MAIL: There are "
                + fu
                + " new msgs in the mail spool, totalling "
                + tchars
                + " characters.");
        notify(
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
    if (full == 0) {
      for (MailItem mp : mail.all()) {
        if (mp.from == who) {
          fr++;
        }
        if (mp.to == who) {
          tr++;
        }
      }
      notify(ctx, player, target.getName() + " sent " + fr + " messages.");
      notify(ctx, player, target.getName() + " has " + tr + " messages.");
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
        if (full == 2) {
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
        if (full == 2) {
          tchars += mail.message(mp.number).length();
        }
      }
    }
    notify(ctx, player, "Mail statistics for " + target.getName() + ":");
    if (full == 1) {
      notify(
          ctx, player, (fc + fr + fu) + " messages sent, " + fu + " unread, " + fc + " cleared.");
      notify(
          ctx,
          player,
          (tc + tr + tu) + " messages received, " + tu + " unread, " + tc + " cleared.");
    } else {
      notify(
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
      notify(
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
      notify(ctx, player, "Last is dated " + last);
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
    long now = now(db);
    long expireSecs = mail.expiration * 86400L;
    for (MailItem mp : mail.allCopy()) {
      OptionalLong then = TimeFunctions.ctimeSeconds(db, mp.time);
      if (then.isPresent() && now - then.getAsLong() > expireSecs && !mp.has(Mail.M_SAFE)) {
        mail.remove(mp);
      }
    }
  }

  // ---------------------------------------------------------------- mail aliases

  /** {@code ExpMail}: wizards. */
  private static boolean expMail(Database db, MushObject player) {
    return AttributeAccess.isWizard(db, player);
  }

  private static boolean isGodRef(int ref) {
    return ref == Database.GOD.number();
  }

  /**
   * {@code get_malias}: {@code #n} (for wizards: the n-th alias) or {@code *name} -- the player's
   * own alias of that exact name, or God's.
   */
  static MailAlias getAlias(Database db, Mail mail, MushObject player, String alias) {
    if (alias.startsWith("#") && expMail(db, player)) {
      int x = CNumbers.atoi(alias, 1, alias.length());
      return x < 0 || x >= mail.aliases.size() ? null : mail.aliases.get(x);
    }
    if (!alias.startsWith("*")) {
      return null;
    }
    String name = alias.substring(1);
    int me = player.getDbRef().number();
    for (MailAlias m : mail.aliases) {
      if ((m.owner == me || isGodRef(m.owner)) && name.equals(m.name)) {
        return m;
      }
    }
    return null;
  }

  /**
   * {@code do_malias_send}: message {@code number} to each member; for a member that isn't a player
   * (any more), God gets an error message instead.
   */
  private static void aliasSend(
      ExecutionContext ctx,
      Mail mail,
      MushObject player,
      String alias,
      String listto,
      String subject,
      int number,
      int flags,
      boolean silent) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Mail alias " + alias + " not found.");
      return;
    }
    for (int vic : new ArrayList<>(m.members)) {
      MushObject member = vic < 0 ? null : db.get(vic);
      if (member != null && member.getType() == ObjectType.PLAYER) {
        send(ctx, mail, player, vic, listto, subject, number, flags, silent);
      } else {
        MushObject god = db.get(Database.GOD);
        send(
            ctx,
            mail,
            god,
            Database.GOD.number(),
            listto,
            subject,
            addMailMessage(ctx, mail, player, "Alias Error: Bad Player " + vic + " for " + alias),
            0,
            silent);
      }
    }
  }

  /** {@code do_malias_create}. */
  private static void aliasCreate(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String tolist) {
    Database db = ctx.database();
    if (player.getType() != ObjectType.PLAYER) {
      notify(ctx, player, "MAIL: Only players may create mail aliases.");
      return;
    }
    if (alias.isEmpty() || tolist.isEmpty()) {
      notify(ctx, player, "MAIL: What alias do you want to create?.");
      return;
    }
    if (alias.charAt(0) != '*') {
      notify(ctx, player, "MAIL: All Mail aliases must begin with '*'.");
      return;
    }
    if (alias.length() > 31) {
      notify(ctx, player, "MAIL: Alias name too long, truncated.");
      alias = alias.substring(0, 31);
    }
    if (getAlias(db, mail, player, alias) != null) {
      notify(ctx, player, "MAIL: Mail Alias '" + alias + "' already exists.");
      return;
    }
    if (mail.aliasSlots == 0) {
      mail.aliasSlots = Mail.MA_INC;
    } else if (mail.aliases.size() >= mail.aliasSlots) {
      mail.aliasSlots += Mail.MA_INC;
    }
    String name = alias.substring(1);
    MailAlias m = new MailAlias(player.getDbRef().number(), name, name);
    for (String head : recipientTokens(tolist, Mail.MALIAS_LEN - 1)) {
      MushObject target;
      if (CLocale.equalsIgnoreCase(head, "me")) {
        target = player;
      } else if (head.startsWith("#")) {
        target = db.get(CNumbers.atoi(head, 1, head.length()));
        if (!MushObject.isGood(target)) {
          target = null;
        }
      } else {
        target = ObjectMatching.lookupPlayer(db, player, head);
      }
      if (target == null || target.getType() != ObjectType.PLAYER) {
        notify(ctx, player, "MAIL: No such player.");
      } else {
        notify(
            ctx,
            player,
            "MAIL: "
                + Looking.unparseObject(ctx, player, target.getDbRef(), false)
                + " added to alias "
                + alias);
        m.members.add(target.getDbRef().number());
      }
    }
    mail.aliases.add(m);
    notify(ctx, player, "MAIL: Alias set '" + alias + "' defined.");
  }

  /** {@code do_malias_list}: the members, newest first. */
  private static void aliasList(ExecutionContext ctx, Mail mail, MushObject player, String alias) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Alias '" + alias + "' not found.");
      return;
    }
    if (!expMail(db, player) && player.getDbRef().number() != m.owner && !isGodRef(m.owner)) {
      notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    StringBuilder buf = new StringBuilder();
    Lbuf.appendSafeStr(buf, "MAIL: Alias *" + m.name + ": ");
    for (int i = m.members.size() - 1; i >= 0; i--) {
      Lbuf.appendSafeStr(buf, name(db, m.members.get(i)));
      Lbuf.appendTruncating(buf, " ");
    }
    notify(ctx, player, buf.toString());
  }

  /** {@code do_malias_list_all}: God's aliases and the player's own (God sees all). */
  private static void aliasListAll(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    boolean notified = false;
    for (MailAlias m : mail.aliases) {
      if (isGodRef(m.owner)
          || m.owner == player.getDbRef().number()
          || AttributeAccess.isGod(player)) {
        if (!notified) {
          notify(ctx, player, "Name         Description                         Owner");
          notified = true;
        }
        notify(
            ctx,
            player,
            String.format(
                Locale.ROOT,
                "%-12.12s %-35.35s %-15.15s",
                m.name,
                m.description,
                name(db, m.owner)));
      }
    }
    notify(ctx, player, "*****  End of Mail Aliases *****");
  }

  /** {@code do_malias_adminlist}: every alias with its number, for wizards. */
  private static void aliasAdminList(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    if (!expMail(db, player)) {
      aliasListAll(ctx, mail, player);
      return;
    }
    notify(ctx, player, "Num  Name       Description                              Owner");
    int i = 0;
    for (MailAlias m : mail.aliases) {
      notify(
          ctx,
          player,
          String.format(
              Locale.ROOT,
              "%-4d %-10.10s %-40.40s %-11.11s",
              i++,
              m.name,
              m.description,
              name(db, m.owner)));
    }
    notify(ctx, player, "***** End of Mail Aliases *****");
  }

  /** {@code do_malias_desc}. */
  private static void aliasDesc(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String desc) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Alias " + alias + " not found.");
    } else if (!isGodRef(m.owner) || expMail(db, player)) {
      if (desc.length() > 63) {
        notify(ctx, player, "MAIL: Description too long, truncated.");
        desc = desc.substring(0, 63);
      }
      m.description = desc;
      notify(ctx, player, "MAIL: Description changed.");
    } else {
      notify(ctx, player, "MAIL: Permission denied.");
    }
  }

  /** {@code do_malias_chown}: wizards only. */
  private static void aliasChown(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String owner) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Alias " + alias + " not found.");
      return;
    }
    if (!expMail(db, player)) {
      notify(ctx, player, "MAIL: You cannot do that!");
      return;
    }
    MushObject no = ObjectMatching.lookupPlayer(db, player, owner);
    if (no == null) {
      notify(ctx, player, "MAIL: I do not see that here.");
      return;
    }
    m.owner = no.getDbRef().number();
    notify(ctx, player, "MAIL: Owner changed for alias.");
  }

  /** {@code parse_dbref}: all digits, else NOTHING. */
  private static int parseDbref(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (!CLocale.isDigit(s.charAt(i))) {
        return DbRef.NOTHING.number();
      }
    }
    int x = CNumbers.atoi(s);
    return x >= 0 ? x : DbRef.NOTHING.number();
  }

  /** {@code do_malias_add}. */
  private static void aliasAdd(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String person) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Alias " + alias + " not found.");
      return;
    }
    MushObject thing = null;
    if (person.startsWith("#")) {
      int ref = parseDbref(person.substring(1));
      thing = ref < 0 ? null : db.get(ref);
      if (thing == null || thing.getType() != ObjectType.PLAYER) {
        notify(ctx, player, "MAIL: Only players may be added.");
        return;
      }
    }
    if (thing == null) {
      thing = ObjectMatching.lookupPlayer(db, player, person);
    }
    if (thing == null) {
      notify(ctx, player, "MAIL: I do not see that person here.");
      return;
    }
    if (isGodRef(m.owner) && !expMail(db, player)) {
      notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    int ref = thing.getDbRef().number();
    if (m.members.contains(ref)) {
      notify(ctx, player, "MAIL: That person is already on the list.");
      return;
    }
    if (m.members.size() >= Mail.MALIAS_LEN - 1) {
      notify(ctx, player, "MAIL: The list is full.");
      return;
    }
    m.members.add(ref);
    notify(ctx, player, "MAIL: " + thing.getName() + " added to " + m.name);
  }

  /** {@code do_malias_remove}: the message comes whether or not they were on it. */
  private static void aliasRemove(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String person) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Alias not found.");
      return;
    }
    if (isGodRef(m.owner) && !expMail(db, player)) {
      notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    int thing = DbRef.NOTHING.number();
    if (person.startsWith("#")) {
      thing = parseDbref(person.substring(1));
    }
    if (thing == DbRef.NOTHING.number()) {
      MushObject found = ObjectMatching.lookupPlayer(db, player, person);
      if (found != null) {
        thing = found.getDbRef().number();
      }
    }
    if (thing == DbRef.NOTHING.number()) {
      notify(ctx, player, "MAIL: I do not see that person here.");
      return;
    }
    m.members.remove(Integer.valueOf(thing));
    notify(ctx, player, "MAIL: " + name(db, thing) + " removed from alias " + alias + ".");
  }

  /** {@code do_malias_delete}: the owner's or a wizard's. */
  private static void aliasDelete(
      ExecutionContext ctx, Mail mail, MushObject player, String alias) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: Not a valid alias. Remember to prefix the alias name with *.");
      return;
    }
    if (m.owner == player.getDbRef().number() || expMail(db, player)) {
      mail.aliases.remove(m);
      notify(ctx, player, "MAIL: Alias Deleted.");
    } else {
      notify(ctx, player, "MAIL: Alias not found.");
    }
  }

  /** {@code do_malias_rename}. */
  private static void aliasRename(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String newname) {
    Database db = ctx.database();
    MailAlias m = getAlias(db, mail, player, alias);
    if (m == null) {
      notify(ctx, player, "MAIL: I cannot find that alias!");
      return;
    }
    if (!expMail(db, player) && m.owner != player.getDbRef().number()) {
      notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    if (!newname.startsWith("*")) {
      notify(ctx, player, "MAIL: Bad alias.");
      return;
    }
    if (newname.length() > 31) {
      notify(ctx, player, "MAIL: Alias name too long, truncated.");
      newname = newname.substring(0, 31);
    }
    if (getAlias(db, mail, player, newname) != null) {
      notify(ctx, player, "MAIL: That name already exists!");
      return;
    }
    m.name = newname.substring(1);
    notify(ctx, player, "MAIL: Mailing Alias renamed.");
  }

  // ---------------------------------------------------------------- shared bits

  private static void notify(ExecutionContext ctx, MushObject target, String msg) {
    Notify.notify(ctx, target, msg);
  }

  /** {@code Name(x)}; empty for a dbref outside the database. */
  static String name(Database db, int ref) {
    MushObject x = ref < 0 ? null : db.get(ref);
    return x == null ? "" : x.getName();
  }

  /** {@code Connected(x) && (!Hidden(x) || See_Hidden(viewer))}: the "(Conn)" mark. */
  private static boolean connectedFor(Database db, MushObject viewer, int ref) {
    MushObject x = ref < 0 ? null : db.get(ref);
    return x != null
        && x.hasFlag(Flag.CONNECTED)
        && (!x.hasFlag(Flag.DARK) || AttributeAccess.seeHidden(db, viewer));
  }

  /** {@code status_chars}. */
  private static String statusChars(MailItem mp) {
    return new String(
        new char[] {
          mp.isRead() ? '-' : 'N',
          mp.has(Mail.M_SAFE) ? 'S' : '-',
          mp.has(Mail.M_CLEARED) ? 'C' : '-',
          mp.has(Mail.M_URGENT) ? 'U' : '-',
          mp.has(Mail.M_MASS) ? 'M' : '-',
          mp.has(Mail.M_FORWARD) ? 'F' : '-',
          mp.has(Mail.M_TAG) ? '+' : '-'
        });
  }

  /** {@code status_string}. */
  private static String statusString(MailItem mp) {
    StringBuilder s = new StringBuilder(mp.isRead() ? "Read " : "Unread ");
    if (mp.has(Mail.M_CLEARED)) {
      s.append("Cleared ");
    }
    if (mp.has(Mail.M_URGENT)) {
      s.append("Urgent ");
    }
    if (mp.has(Mail.M_MASS)) {
      s.append("Mass ");
    }
    if (mp.has(Mail.M_FORWARD)) {
      s.append("Fwd ");
    }
    if (mp.has(Mail.M_TAG)) {
      s.append("Tagged ");
    }
    if (mp.has(Mail.M_SAFE)) {
      s.append("Safe");
    }
    return s.toString();
  }

  /** C's {@code time(NULL)}: the database clock. */
  private static long now(Database db) {
    return db.clock().instant().getEpochSecond();
  }
}
