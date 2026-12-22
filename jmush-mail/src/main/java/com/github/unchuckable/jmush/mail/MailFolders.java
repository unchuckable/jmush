package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import java.util.EnumSet;
import java.util.Set;

/**
 * {@code mail.c}'s folders: a player's current one ({@code MAILCURF}) and their names ({@code
 * MAILFOLDERS}).
 */
final class MailFolders {

  private MailFolders() {
    // static helpers, do not instantiate
  }

  private static final Set<AttributeFlag> FOLDERS_FLAGS =
      EnumSet.of(
          AttributeFlag.MDARK, AttributeFlag.WIZARD, AttributeFlag.NOPROG, AttributeFlag.LOCK);

  /** {@code do_mail_change_folder}. */
  static void changeFolder(
      ExecutionContext ctx, Mail mail, MushObject player, String fld, String newname) {
    Database db = ctx.database();
    if (fld.isEmpty()) {
      for (int f = Mail.MAX_FOLDERS; f >= 0; f--) {
        MailReading.checkMail(ctx, mail, player, f, true);
      }
      int current = playerFolder(db, player);
      MailSupport.notify(
          ctx,
          player,
          "MAIL: Current folder is " + current + " [" + folderName(db, player, current) + "].");
      return;
    }
    int folder = parseFolder(db, player, fld);
    if (folder < 0) {
      MailSupport.notify(ctx, player, "MAIL: What folder is that?");
      return;
    }
    if (!newname.isEmpty()) {
      if (newname.length() > CBuffers.MBUF_SIZE) {
        MailSupport.notify(ctx, player, "MAIL: Folder name too long");
        return;
      }
      for (int i = 0; i < newname.length(); i++) {
        if (!CLocale.isAlnum(newname.charAt(i))) {
          MailSupport.notify(ctx, player, "MAIL: Illegal folder name");
          return;
        }
      }
      // add_folder_name upcases the caller's buffer, so the message shows it uppercased
      String upper = CLocale.toUpper(newname);
      addFolderName(db, player, folder, upper);
      MailSupport.notify(ctx, player, "MAIL: Folder " + folder + " now named '" + upper + "'");
    } else {
      setPlayerFolder(player, folder);
      MailSupport.notify(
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
  static int parseFolder(Database db, MushObject player, String text) {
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
    int old = NameMatching.stringMatchAt(db.text(), folders, pat);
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
    int old = str.isEmpty() ? -1 : NameMatching.stringMatchAt(db.text(), str, pat);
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
}
