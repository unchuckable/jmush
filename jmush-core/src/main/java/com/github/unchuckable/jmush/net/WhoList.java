package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.SiteRule;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Connections.LoggedOutCommand;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.Power;
import java.util.Locale;

/** {@code dump_users}: WHO, DOING and SESSION. */
final class WhoList {

  private final GameServer server;

  WhoList(GameServer server) {
    this.server = server;
  }

  /**
   * {@code dump_users(e, match, key)}: the list for {@code e}, names starting with {@code match}.
   */
  void dump(Descriptor e, String match, LoggedOutCommand key) {
    Database db = server.database();
    String prefix = CLocale.stripLeading(match);
    if (prefix.isEmpty()) {
      prefix = null;
    }
    // a connection not logged in reads player #0 (C's d->player), never a wizard
    MushObject viewer = e.isConnected() ? e.player : db.get(0);
    boolean wizardWho = viewer != null && wizardWho(db, viewer);
    boolean seeHidden = viewer != null && AttributeAccess.seeHidden(db, viewer);
    boolean html = e.puebloClient && viewer != null && viewer.hasFlag(Flag.HTML);
    if (html) {
      server.queueString(e, "<pre>");
    }
    if (key == LoggedOutCommand.SESSION) {
      e.queueRaw("                               ");
      e.queueRaw("     Characters Input----  Characters Output---\r\n");
    }
    e.queueRaw("Player Name        On For Idle ");
    if (key == LoggedOutCommand.SESSION) {
      e.queueRaw("Port Pend  Lost     Total  Pend  Lost     Total\r\n");
    } else if (e.isConnected() && wizardWho && key == LoggedOutCommand.WHO) {
      e.queueRaw("  Room    Cmds   Host\r\n");
    } else {
      server.queueString(e, wizardWho || seeHidden ? "  " : " ");
      server.queueString(e, db.doingHeader());
      server.queueString(e, "\r\n");
    }
    long now = server.now();
    int count = 0;
    for (Descriptor d : server.descriptors()) {
      if (!d.isConnected()) {
        continue;
      }
      MushObject p = d.player;
      boolean hidden = p.hasFlag(Flag.DARK);
      if (hidden && !(e.isConnected() && (wizardWho || seeHidden))) {
        continue;
      }
      count++;
      if (prefix != null && !NameMatching.stringPrefix(db.text(), p.getName(), 0, prefix)) {
        continue;
      }
      if (key == LoggedOutCommand.SESSION && !(wizardWho && e.isConnected()) && p != e.player) {
        continue;
      }
      StringBuilder flags = new StringBuilder();
      if (e.isConnected() && wizardWho) {
        if (hidden) {
          flags.append(d.autoDark ? 'd' : 'D');
        }
        if (p.hasFlag(Flag.UNFINDABLE)) {
          flags.append('U');
        } else {
          MushObject room = Locations.whereRoom(db, p);
          if (room == null || room.hasFlag(Flag.UNFINDABLE)) {
            flags.append('u');
          }
        }
        if (p.hasFlag(Flag.SUSPECT)) {
          flags.append('+');
        }
      } else if (e.isConnected() && seeHidden && hidden) {
        flags.append(d.autoDark ? 'd' : 'D');
      }
      String name = p.getName().length() <= 16 ? p.getName() : p.getName().substring(0, 16);
      String on = onFor(now - d.connectedAt);
      String idle = idle(now - d.lastTime);
      String line;
      if (e.isConnected() && wizardWho && key == LoggedOutCommand.WHO) {
        line =
            String.format(
                Locale.ROOT,
                "%-16s%9s %4s%-3s#%-6d%5d%3s%-25s\r\n",
                name,
                on,
                idle,
                flags,
                p.getLocation().number(),
                d.commandCount,
                siteFlags(d.hostInfo),
                site(d.address));
      } else if (key == LoggedOutCommand.SESSION) {
        line =
            String.format(
                Locale.ROOT,
                "%-16s%9s %4s%5d%5d%6d%10d%6d%6d%10d\r\n",
                name,
                on,
                idle,
                d.number,
                d.inputSize,
                d.inputLost,
                d.inputTotal,
                d.outputSize,
                d.outputLost,
                d.outputTotal);
      } else if (wizardWho || seeHidden) {
        line = String.format(Locale.ROOT, "%-16s%9s %4s%-3s%s\r\n", name, on, idle, flags, d.doing);
      } else {
        line = String.format(Locale.ROOT, "%-16s%9s %4s  %s\r\n", name, on, idle, d.doing);
      }
      server.queueString(e, line);
    }
    int max = server.database().config().maxPlayers();
    e.queueRaw(
        String.format(
            Locale.ROOT,
            "%d Player%slogged in, %d record, %s maximum.\r\n",
            count,
            count == 1 ? " " : "s ",
            server.recordPlayers,
            max == -1 ? "no" : Integer.toString(max)));
    if (html) {
      server.queueString(e, "</pre>");
    }
  }

  /** {@code Wizard_Who}: the expanded_who power, or a wizard or royalty. */
  private static boolean wizardWho(Database db, MushObject p) {
    return p.hasPower(Power.EXPANDED_WHO)
        || AttributeAccess.isWizard(db, p)
        || AttributeAccess.isRoyalty(p);
  }

  /**
   * {@code dump_users}' site flags for wizards: F(orbidden), R(egistration), +(suspect), G(uest).
   */
  private static String siteFlags(int hostInfo) {
    StringBuilder flags = new StringBuilder();
    if ((hostInfo & SiteRule.FORBIDDEN) != 0) {
      flags.append('F');
    }
    if ((hostInfo & SiteRule.REGISTRATION) != 0) {
      flags.append('R');
    }
    if ((hostInfo & SiteRule.SUSPECT) != 0) {
      flags.append('+');
    }
    if ((hostInfo & SiteRule.NO_GUEST) != 0) {
      flags.append('G');
    }
    return flags.toString();
  }

  /** {@code trimmed_site}: at most {@code site_chars} characters (0: all). */
  private String site(String address) {
    int chars = server.database().config().siteChars();
    return chars == 0 || address.length() <= chars ? address : address.substring(0, chars);
  }

  /** {@code time_format_1}: {@code [Nd ]hh:mm}. */
  static String onFor(long seconds) {
    long dt = Math.max(0, seconds);
    long days = dt / 86400;
    long hours = dt % 86400 / 3600;
    long minutes = dt % 3600 / 60;
    return days > 0
        ? String.format(Locale.ROOT, "%dd %02d:%02d", days, hours, minutes)
        : String.format(Locale.ROOT, "%02d:%02d", hours, minutes);
  }

  /**
   * {@code time_format_2}: the largest unit only -- {@code 3d}, {@code 2h}, {@code 5m}, {@code 9s}.
   */
  static String idle(long seconds) {
    long dt = Math.max(0, seconds);
    if (dt >= 86400) {
      return dt / 86400 + "d";
    } else if (dt >= 3600) {
      return dt / 3600 + "h";
    } else if (dt >= 60) {
      return dt / 60 + "m";
    }
    return dt + "s";
  }
}
