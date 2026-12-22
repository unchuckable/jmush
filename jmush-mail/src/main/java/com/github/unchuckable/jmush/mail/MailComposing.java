package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code mail.c}'s writing and sending: a message in progress ({@code MAILTO}, {@code MAILMSG},
 * ...), forwards, replies and {@code /quick}, recipient lists, delivery.
 */
final class MailComposing {

  private MailComposing() {
    // static helpers, do not instantiate
  }

  // EV_STRIP | EV_FCHECK | EV_EVAL: a signature
  private static final EvalFlags SIGNATURE_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  // EV_EVAL | EV_FCHECK | EV_NO_COMPRESS: a message's text
  static final EvalFlags MESSAGE_FLAGS = EvalFlags.DEFAULT.withSpaceCompression(false);

  /** {@code do_expmail_start}: starts a message to {@code arg} about {@code subject}. */
  static boolean expmailStart(
      ExecutionContext ctx, Mail mail, MushObject player, String arg, String subject) {
    if (arg.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: I do not know whom you want to mail.");
      return false;
    }
    if (subject.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: No subject.");
      return false;
    }
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: Mail message already in progress.");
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
    MailSupport.notify(
        ctx, player, "MAIL: You are sending mail to '" + nameList(ctx.database(), tolist) + "'.");
    return true;
  }

  /** {@code do_mail_cc}: more recipients for the message in progress, before the others. */
  static void cc(ExecutionContext ctx, Mail mail, MushObject player, String arg) {
    if (!player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: No mail message in progress.");
      return;
    }
    if (arg.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: I do not know whom you want to mail.");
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
    MailSupport.notify(
        ctx,
        player,
        "MAIL: You are sending mail to '" + nameList(ctx.database(), full.toString()) + "'.");
  }

  /** {@code do_expmail_stop}: sends the message in progress, with {@code flags} added. */
  static void expmailStop(ExecutionContext ctx, Mail mail, MushObject player, int flags) {
    String tolist = AttributeAccess.get(player, BuiltinAttributes.MAILTO).text();
    String msg = AttributeAccess.get(player, BuiltinAttributes.MAILMSG).text();
    String sub = AttributeAccess.get(player, BuiltinAttributes.MAILSUB).text();
    String mailflags = AttributeAccess.get(player, BuiltinAttributes.MAILFLAGS).text();
    if (tolist.isEmpty() || msg.isEmpty() || !player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: No such message to send.");
    } else {
      toList(ctx, mail, player, tolist, sub, msg, flags | CNumbers.atoi(mailflags), false);
    }
    player.removeFlag(Flag.PLAYER_MAILS);
  }

  /** {@code do_edit_msg}: replaces text in the message in progress. */
  static void editMessage(ExecutionContext ctx, MushObject player, String from, String to) {
    if (!player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: No message in progress.");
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
    MailSupport.notify(ctx, player, "Text edited.");
  }

  /** {@code do_mail_proof}: shows the message in progress, evaluated. */
  static void proof(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    String mailto = AttributeAccess.get(player, BuiltinAttributes.MAILTO).text();
    AttributeValue raw = player.getAttribute(BuiltinAttributes.MAILMSG);
    if (raw == null) {
      MailSupport.notify(ctx, player, "MAIL: No text.");
      return;
    }
    String msg = exec(ctx, player, raw.text(), EvalFlags.DEFAULT);
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      AttributeValue sub = player.getAttribute(BuiltinAttributes.MAILSUB);
      MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
      MailSupport.notify(
          ctx,
          player,
          String.format(
              Locale.ROOT,
              "From:  %-" + MailSupport.NAME_WIDTH + "s  Subject: %-35s\nTo: %s",
              player.getName(),
              sub == null ? "(null)" : sub.text(),
              nameList(db, mailto)));
      MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
      MailSupport.notify(ctx, player, msg);
      MailSupport.notify(ctx, player, MailSupport.DASH_LINE);
    } else {
      MailSupport.notify(ctx, player, "MAIL: No message in progress.");
    }
  }

  /** Whether {@code player} may start a message from message {@code msg}; says why not. */
  private static boolean mayStartFrom(ExecutionContext ctx, MushObject player, String msg) {
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: Mail message already in progress.");
      return false;
    }
    if (msg.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: No message list.");
      return false;
    }
    return true;
  }

  /** Message number {@code msg}, or {@code null} after saying one can't {@code verb} it. */
  private static MailItem original(
      ExecutionContext ctx, Mail mail, MushObject player, String msg, String verb) {
    int num = CNumbers.atoi(msg);
    if (num == 0) {
      MailSupport.notify(ctx, player, "MAIL: I don't understand that message number.");
      return null;
    }
    MailItem mp = MailReading.fetch(ctx.database(), mail, player, num);
    if (mp == null) {
      MailSupport.notify(ctx, player, "MAIL: You can't " + verb + " non-existent messages.");
    }
    return mp;
  }

  /** The recipient list of a reply to all: the message's other recipients, then its sender. */
  private static String everyone(Database db, MailItem mp) {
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
        Lbuf.appendSafeStr(names, MailSupport.name(db, CNumbers.atoi(p)));
        Lbuf.appendTruncating(names, "\"");
        Lbuf.appendSafeStr(names, " ");
      }
    }
    Lbuf.appendTruncating(names, " ");
    Lbuf.appendTruncating(names, "\"");
    Lbuf.appendSafeStr(names, MailSupport.name(db, mp.from));
    Lbuf.appendTruncating(names, "\"");
    return names.toString();
  }

  /** {@code do_mail_fwd}: starts a message carrying message {@code msg}'s text. */
  static void forward(
      ExecutionContext ctx, Mail mail, MushObject player, String msg, String tolist) {
    Database db = ctx.database();
    if (!mayStartFrom(ctx, player, msg)) {
      return;
    }
    if (tolist.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: To whom should I forward?");
      return;
    }
    MailItem mp = original(ctx, mail, player, msg, "forward");
    if (mp == null) {
      return;
    }
    if (expmailStart(
        ctx,
        mail,
        player,
        tolist,
        mp.subject + " (fwd from " + MailSupport.name(db, mp.from) + ")")) {
      String text = mail.message(mp.number);
      if (db.config().patchEnabled(ProductionPatch.MAIL_SEPARATOR)) {
        // MAIL_SEPARATOR: a line after the forwarded text, so what is added later stands apart.
        // Guess (the description says no more): the dash line @mail's displays use, on a line of
        // its own -- the text is evaluated when sent, so %r is a line break there
        text = Lbuf.cap(text + "%r" + MailSupport.DASH_LINE + "%r");
      }
      player.setAttribute(BuiltinAttributes.MAILMSG, text);
      addMailFlags(player, Mail.M_FORWARD);
    }
  }

  private static void addMailFlags(MushObject player, int flag) {
    AttributeValue old = player.getAttribute(BuiltinAttributes.MAILFLAGS);
    int flags = old == null ? 0 : CNumbers.atoi(old.text());
    player.setAttribute(BuiltinAttributes.MAILFLAGS, Integer.toString(flags | flag));
  }

  /** {@code do_mail_reply}: starts a reply to the sender (and, with {@code all}, everyone). */
  static void reply(
      ExecutionContext ctx, Mail mail, MushObject player, String msg, boolean all, int key) {
    Database db = ctx.database();
    if (!mayStartFrom(ctx, player, msg)) {
      return;
    }
    MailItem mp = original(ctx, mail, player, msg, "reply to");
    if (mp == null) {
      return;
    }
    String tolist = all ? everyone(db, mp) : msg;
    String subject = mp.subject.startsWith("Re:") ? mp.subject : "Re: " + mp.subject;
    if (expmailStart(ctx, mail, player, tolist, subject)) {
      if ((key & MailCommands.MAIL_QUOTE) != 0) {
        String from = MailSupport.name(db, mp.from);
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
  static void quick(ExecutionContext ctx, Mail mail, MushObject player, String arg1, String arg2) {
    if (arg1.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: I don't know who you want to mail.");
      return;
    }
    if (arg2.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: No message.");
      return;
    }
    if (player.hasFlag(Flag.PLAYER_MAILS)) {
      MailSupport.notify(ctx, player, "MAIL: Mail message already in progress.");
      return;
    }
    ParseTo parse = new ParseTo(arg1, ctx.database().config().spaceCompress());
    String to = parse.next('/', 0);
    if (parse.done()) {
      MailSupport.notify(ctx, player, "MAIL: No subject.");
      return;
    }
    String subject = parse.rest();
    toList(ctx, mail, player, numList(ctx, mail, player, to), subject, arg2, 0, false);
  }

  /**
   * C's recipient-list scan (in {@code make_numlist}, {@code mail_to_list} and {@code
   * do_malias_create}): space-separated words, a {@code "} quoting up to the next one -- including
   * C's handling of a quote inside a word, which drops the word's first character.
   */
  static List<String> recipientTokens(String arg, int limit) {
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
        MailItem temp = MailReading.fetch(db, mail, player, num);
        if (temp == null) {
          MailSupport.notify(ctx, player, "MAIL: You can't reply to nonexistent mail.");
          return null;
        }
        Lbuf.appendSafeStr(buf, temp.from + " ");
      } else if (head.startsWith("*")) {
        if (MailAliases.find(db, mail, player, head) == null) {
          MailSupport.notify(ctx, player, "MAIL: Alias '" + head + "' does not exist.");
          return null;
        }
        Lbuf.appendSafeStr(buf, head);
        Lbuf.appendTruncating(buf, " ");
      } else {
        MushObject target = ObjectMatching.lookupPlayer(db, player, head);
        if (target == null) {
          MailSupport.notify(ctx, player, "MAIL: '" + head + "' does not exist.");
          return null;
        }
        Lbuf.appendSafeStr(buf, target.getDbRef().number() + " ");
      }
    }
    if (buf.isEmpty()) {
      MailSupport.notify(ctx, player, "MAIL: No players specified.");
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
      Lbuf.appendSafeStr(names, p.charAt(0) == '*' ? p : MailSupport.name(db, CNumbers.atoi(p)));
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
        if (MailAliases.find(db, mail, player, head) == null) {
          return;
        }
        MailAliases.sendTo(ctx, mail, player, head, tolist, subject, number, flags, silent);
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
  static int addMailMessage(ExecutionContext ctx, Mail mail, MushObject player, String message) {
    String signature = AttributeAccess.get(player, BuiltinAttributes.SIGNATURE).text();
    String sig = exec(ctx, player, signature, SIGNATURE_FLAGS);
    String msg = exec(ctx, player, message, MESSAGE_FLAGS);
    return mail.addMessage(msg + " " + sig);
  }

  /** {@code exec(player, player, flags, text)}. */
  static String exec(ExecutionContext ctx, MushObject player, String text, EvalFlags flags) {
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
  static void send(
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
      MailSupport.notify(ctx, player, "MAIL: You cannot send mail to non-existent people.");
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
      MailSupport.notify(ctx, player, "MAIL: You sent your message to " + to.getName() + ".");
    }
    MailSupport.notify(ctx, to, "MAIL: You have a new message from " + player.getName() + ".");
    Verbs.didIt(ctx, player, to)
        .message(BuiltinAttributes.MAIL, null)
        .action(BuiltinAttributes.AMAIL)
        .perform();
  }
}
