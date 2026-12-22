package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;

/** What the rest of the mailer shares: names, flags as text, the lines around a listing. */
final class MailSupport {

  private MailSupport() {
    // static helpers, do not instantiate
  }

  static final String DASH_LINE =
      "---------------------------------------------------------------------------";

  // PLAYER_NAME_LIMIT - 6, the width of a sender's name
  static final int NAME_WIDTH = 16;

  private static final String DASHES = "--------------------------------";

  static void notify(ExecutionContext ctx, MushObject target, String msg) {
    Notify.notify(ctx, target, msg);
  }

  /** {@code Name(x)}; empty for a dbref outside the database. */
  static String name(Database db, int ref) {
    MushObject x = ref < 0 ? null : db.get(ref);
    return x == null ? "" : x.getName();
  }

  /** {@code Connected(x) && (!Hidden(x) || See_Hidden(viewer))}: the "(Conn)" mark. */
  static boolean connectedFor(Database db, MushObject viewer, int ref) {
    MushObject x = ref < 0 ? null : db.get(ref);
    return x != null
        && x.hasFlag(Flag.CONNECTED)
        && (!x.hasFlag(Flag.DARK) || AttributeAccess.seeHidden(db, viewer));
  }

  /** {@code status_chars}. */
  static String statusChars(MailItem mp) {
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
  static String statusString(MailItem mp) {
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
  static long now(Database db) {
    return db.clock().instant().getEpochSecond();
  }

  static boolean isGodRef(int ref) {
    return ref == Database.GOD.number();
  }

  /** {@code %.*s} of the 32 dashes: a negative precision prints them all. */
  static String dashes(int n) {
    return n < 0 ? DASHES : DASHES.substring(0, Math.min(n, DASHES.length()));
  }
}
