package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import java.util.ArrayList;
import java.util.Locale;

/**
 * {@code mail.c}'s mail aliases ({@code malias_*}): {@code @malias}'s switches and sending to an
 * alias. The {@code @malias} command itself is {@link MailCommands#malias}.
 */
final class MailAliases {

  private MailAliases() {}

  /**
   * {@code get_malias}: {@code #n} (for wizards: the n-th alias) or {@code *name} -- the player's
   * own alias of that exact name, or God's.
   */
  static MailAlias find(Database db, Mail mail, MushObject player, String alias) {
    if (alias.startsWith("#") && MailCommands.expMail(db, player)) {
      int x = CNumbers.atoi(alias, 1, alias.length());
      return x < 0 || x >= mail.aliases.size() ? null : mail.aliases.get(x);
    }
    if (!alias.startsWith("*")) {
      return null;
    }
    String name = alias.substring(1);
    int me = player.getDbRef().number();
    for (MailAlias m : mail.aliases) {
      if ((m.owner == me || MailCommands.isGodRef(m.owner)) && name.equals(m.name)) {
        return m;
      }
    }
    return null;
  }

  /**
   * {@code do_malias_send}: message {@code number} to each member; for a member that isn't a player
   * (any more), God gets an error message instead.
   */
  static void sendTo(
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
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Mail alias " + alias + " not found.");
      return;
    }
    for (int vic : new ArrayList<>(m.members)) {
      MushObject member = vic < 0 ? null : db.get(vic);
      if (member != null && member.getType() == ObjectType.PLAYER) {
        MailCommands.send(ctx, mail, player, vic, listto, subject, number, flags, silent);
      } else {
        MushObject god = db.get(Database.GOD);
        MailCommands.send(
            ctx,
            mail,
            god,
            Database.GOD.number(),
            listto,
            subject,
            MailCommands.addMailMessage(
                ctx, mail, player, "Alias Error: Bad Player " + vic + " for " + alias),
            0,
            silent);
      }
    }
  }

  /** {@code do_malias_create}. */
  static void create(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String tolist) {
    Database db = ctx.database();
    if (player.getType() != ObjectType.PLAYER) {
      MailCommands.notify(ctx, player, "MAIL: Only players may create mail aliases.");
      return;
    }
    if (alias.isEmpty() || tolist.isEmpty()) {
      MailCommands.notify(ctx, player, "MAIL: What alias do you want to create?.");
      return;
    }
    if (alias.charAt(0) != '*') {
      MailCommands.notify(ctx, player, "MAIL: All Mail aliases must begin with '*'.");
      return;
    }
    if (alias.length() > 31) {
      MailCommands.notify(ctx, player, "MAIL: Alias name too long, truncated.");
      alias = alias.substring(0, 31);
    }
    if (find(db, mail, player, alias) != null) {
      MailCommands.notify(ctx, player, "MAIL: Mail Alias '" + alias + "' already exists.");
      return;
    }
    if (mail.aliasSlots == 0) {
      mail.aliasSlots = Mail.MA_INC;
    } else if (mail.aliases.size() >= mail.aliasSlots) {
      mail.aliasSlots += Mail.MA_INC;
    }
    String name = alias.substring(1);
    MailAlias m = new MailAlias(player.getDbRef().number(), name, name);
    for (String head : MailCommands.recipientTokens(tolist, Mail.MALIAS_LEN - 1)) {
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
        MailCommands.notify(ctx, player, "MAIL: No such player.");
      } else {
        MailCommands.notify(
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
    MailCommands.notify(ctx, player, "MAIL: Alias set '" + alias + "' defined.");
  }

  /** {@code do_malias_list}: the members, newest first. */
  static void list(ExecutionContext ctx, Mail mail, MushObject player, String alias) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Alias '" + alias + "' not found.");
      return;
    }
    if (!MailCommands.expMail(db, player)
        && player.getDbRef().number() != m.owner
        && !MailCommands.isGodRef(m.owner)) {
      MailCommands.notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    StringBuilder buf = new StringBuilder();
    Lbuf.appendSafeStr(buf, "MAIL: Alias *" + m.name + ": ");
    for (int i = m.members.size() - 1; i >= 0; i--) {
      Lbuf.appendSafeStr(buf, MailCommands.name(db, m.members.get(i)));
      Lbuf.appendTruncating(buf, " ");
    }
    MailCommands.notify(ctx, player, buf.toString());
  }

  /** {@code do_malias_list_all}: God's aliases and the player's own (God sees all). */
  static void listAll(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    boolean notified = false;
    for (MailAlias m : mail.aliases) {
      if (MailCommands.isGodRef(m.owner)
          || m.owner == player.getDbRef().number()
          || AttributeAccess.isGod(player)) {
        if (!notified) {
          MailCommands.notify(
              ctx, player, "Name         Description                         Owner");
          notified = true;
        }
        MailCommands.notify(
            ctx,
            player,
            String.format(
                Locale.ROOT,
                "%-12.12s %-35.35s %-15.15s",
                m.name,
                m.description,
                MailCommands.name(db, m.owner)));
      }
    }
    MailCommands.notify(ctx, player, "*****  End of Mail Aliases *****");
  }

  /** {@code do_malias_adminlist}: every alias with its number, for wizards. */
  static void adminList(ExecutionContext ctx, Mail mail, MushObject player) {
    Database db = ctx.database();
    if (!MailCommands.expMail(db, player)) {
      listAll(ctx, mail, player);
      return;
    }
    MailCommands.notify(
        ctx, player, "Num  Name       Description                              Owner");
    int i = 0;
    for (MailAlias m : mail.aliases) {
      MailCommands.notify(
          ctx,
          player,
          String.format(
              Locale.ROOT,
              "%-4d %-10.10s %-40.40s %-11.11s",
              i++,
              m.name,
              m.description,
              MailCommands.name(db, m.owner)));
    }
    MailCommands.notify(ctx, player, "***** End of Mail Aliases *****");
  }

  /** {@code do_malias_desc}. */
  static void describe(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String desc) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Alias " + alias + " not found.");
    } else if (!MailCommands.isGodRef(m.owner) || MailCommands.expMail(db, player)) {
      if (desc.length() > 63) {
        MailCommands.notify(ctx, player, "MAIL: Description too long, truncated.");
        desc = desc.substring(0, 63);
      }
      m.description = desc;
      MailCommands.notify(ctx, player, "MAIL: Description changed.");
    } else {
      MailCommands.notify(ctx, player, "MAIL: Permission denied.");
    }
  }

  /** {@code do_malias_chown}: wizards only. */
  static void chown(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String owner) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Alias " + alias + " not found.");
      return;
    }
    if (!MailCommands.expMail(db, player)) {
      MailCommands.notify(ctx, player, "MAIL: You cannot do that!");
      return;
    }
    MushObject no = ObjectMatching.lookupPlayer(db, player, owner);
    if (no == null) {
      MailCommands.notify(ctx, player, "MAIL: I do not see that here.");
      return;
    }
    m.owner = no.getDbRef().number();
    MailCommands.notify(ctx, player, "MAIL: Owner changed for alias.");
  }

  /** {@code do_malias_add}. */
  static void add(ExecutionContext ctx, Mail mail, MushObject player, String alias, String person) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Alias " + alias + " not found.");
      return;
    }
    MushObject thing = null;
    if (person.startsWith("#")) {
      int ref = CNumbers.parseDbref(person, 1, person.length());
      thing = ref < 0 ? null : db.get(ref);
      if (thing == null || thing.getType() != ObjectType.PLAYER) {
        MailCommands.notify(ctx, player, "MAIL: Only players may be added.");
        return;
      }
    }
    if (thing == null) {
      thing = ObjectMatching.lookupPlayer(db, player, person);
    }
    if (thing == null) {
      MailCommands.notify(ctx, player, "MAIL: I do not see that person here.");
      return;
    }
    if (MailCommands.isGodRef(m.owner) && !MailCommands.expMail(db, player)) {
      MailCommands.notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    int ref = thing.getDbRef().number();
    if (m.members.contains(ref)) {
      MailCommands.notify(ctx, player, "MAIL: That person is already on the list.");
      return;
    }
    if (m.members.size() >= Mail.MALIAS_LEN - 1) {
      MailCommands.notify(ctx, player, "MAIL: The list is full.");
      return;
    }
    m.members.add(ref);
    MailCommands.notify(ctx, player, "MAIL: " + thing.getName() + " added to " + m.name);
  }

  /** {@code do_malias_remove}: the message comes whether or not they were on it. */
  static void remove(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String person) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: Alias not found.");
      return;
    }
    if (MailCommands.isGodRef(m.owner) && !MailCommands.expMail(db, player)) {
      MailCommands.notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    int thing = DbRef.NOTHING.number();
    if (person.startsWith("#")) {
      thing = CNumbers.parseDbref(person, 1, person.length());
    }
    if (thing == DbRef.NOTHING.number()) {
      MushObject found = ObjectMatching.lookupPlayer(db, player, person);
      if (found != null) {
        thing = found.getDbRef().number();
      }
    }
    if (thing == DbRef.NOTHING.number()) {
      MailCommands.notify(ctx, player, "MAIL: I do not see that person here.");
      return;
    }
    m.members.remove(Integer.valueOf(thing));
    MailCommands.notify(
        ctx,
        player,
        "MAIL: " + MailCommands.name(db, thing) + " removed from alias " + alias + ".");
  }

  /** {@code do_malias_delete}: the owner's or a wizard's. */
  static void delete(ExecutionContext ctx, Mail mail, MushObject player, String alias) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(
          ctx, player, "MAIL: Not a valid alias. Remember to prefix the alias name with *.");
      return;
    }
    if (m.owner == player.getDbRef().number() || MailCommands.expMail(db, player)) {
      mail.aliases.remove(m);
      MailCommands.notify(ctx, player, "MAIL: Alias Deleted.");
    } else {
      MailCommands.notify(ctx, player, "MAIL: Alias not found.");
    }
  }

  /** {@code do_malias_rename}. */
  static void rename(
      ExecutionContext ctx, Mail mail, MushObject player, String alias, String newname) {
    Database db = ctx.database();
    MailAlias m = find(db, mail, player, alias);
    if (m == null) {
      MailCommands.notify(ctx, player, "MAIL: I cannot find that alias!");
      return;
    }
    if (!MailCommands.expMail(db, player) && m.owner != player.getDbRef().number()) {
      MailCommands.notify(ctx, player, "MAIL: Permission denied.");
      return;
    }
    if (!newname.startsWith("*")) {
      MailCommands.notify(ctx, player, "MAIL: Bad alias.");
      return;
    }
    if (newname.length() > 31) {
      MailCommands.notify(ctx, player, "MAIL: Alias name too long, truncated.");
      newname = newname.substring(0, 31);
    }
    if (find(db, mail, player, newname) != null) {
      MailCommands.notify(ctx, player, "MAIL: That name already exists!");
      return;
    }
    m.name = newname.substring(1);
    MailCommands.notify(ctx, player, "MAIL: Mailing Alias renamed.");
  }
}
