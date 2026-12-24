package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.List;

/** The mail functions ({@code funceval.c}'s {@code fun_mail} and {@code fun_mailfrom}). */
public final class MailFunctions {

  private static final String NO_SUCH_PLAYER = "#-1 NO SUCH PLAYER";
  private static final String NO_SUCH_MESSAGE = "#-1 NO SUCH MESSAGE";
  private static final String PERMISSION_DENIED = "#-1 PERMISSION DENIED";

  private MailFunctions() {
    // function provider, do not instantiate
  }

  /**
   * {@code mail()}: the executor's message count (folder 0); {@code mail(player)}: that player's
   * read, unread and cleared counts (self or wizards); {@code mail(num)} or {@code
   * mail(player,num)} (self or God): the text of message {@code num} of the current folder.
   */
  @MushFunction(name = "mail", minArgs = 0, maxArgs = 2)
  public static Value mail(ExecutionContext ctx, List<Value> args) {
    Database db = ctx.database();
    Mail mail = Mail.of(db);
    MushObject player = ctx.getExecutor();
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      MailReading.MailCount c = MailReading.count(mail, player, 0);
      return Value.ofInt(c.read() + c.unread());
    }
    MushObject playerask;
    int num;
    String first = args.get(0).asString();
    if (args.size() == 1) {
      if (!CNumbers.isNumber(first)) {
        playerask = ObjectMatching.lookupPlayer(db, player, first);
        if (playerask == null) {
          return Value.of(NO_SUCH_PLAYER);
        }
        if (playerask != player && !AttributeAccess.isWizard(db, player)) {
          return Value.of(PERMISSION_DENIED);
        }
        MailReading.MailCount c = MailReading.count(mail, playerask, 0);
        return Value.of(c.read() + " " + c.unread() + " " + c.cleared());
      }
      playerask = player;
      num = CNumbers.atoi(first);
    } else {
      playerask = ObjectMatching.lookupPlayer(db, player, first);
      if (playerask == null) {
        return Value.of(NO_SUCH_PLAYER);
      }
      if (playerask != player && !AttributeAccess.isGod(player)) {
        return Value.of(PERMISSION_DENIED);
      }
      num = args.get(1).atoi();
    }
    if (num < 1 || playerask.getType() != ObjectType.PLAYER) {
      return Value.of(NO_SUCH_MESSAGE);
    }
    MailItem mp = MailReading.fetch(db, mail, playerask, num);
    return mp == null ? Value.of(NO_SUCH_MESSAGE) : Value.of(Lbuf.cap(mail.message(mp.number)));
  }

  /**
   * {@code mailfrom(num)} or {@code mailfrom(player,num)} (self or wizards): the sender of message
   * {@code num} of the current folder.
   */
  @MushFunction(name = "mailfrom", returns = ResultKind.DBREF, minArgs = 1, maxArgs = 2)
  public static Value mailfrom(ExecutionContext ctx, List<Value> args) {
    Database db = ctx.database();
    Mail mail = Mail.of(db);
    MushObject player = ctx.getExecutor();
    MushObject playerask;
    int num;
    if (args.size() == 1) {
      playerask = player;
      num = args.get(0).atoi();
    } else {
      playerask = ObjectMatching.lookupPlayer(db, player, args.get(0).asString());
      if (playerask == null) {
        return Value.of(NO_SUCH_PLAYER);
      }
      if (playerask != player && !AttributeAccess.isWizard(db, player)) {
        return Value.of(PERMISSION_DENIED);
      }
      num = args.get(1).atoi();
    }
    if (num < 1 || playerask.getType() != ObjectType.PLAYER) {
      return Value.of(NO_SUCH_MESSAGE);
    }
    MailItem mp = MailReading.fetch(db, mail, playerask, num);
    return mp == null ? Value.of(NO_SUCH_MESSAGE) : Value.of("#" + mp.from);
  }
}
