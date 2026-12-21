package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandSwitch;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.List;
import java.util.Locale;

/** {@code comsys.c}'s commands, with {@code command.c}'s table entries for them. */
final class ComsysCommands {

  static final int CBOOT_QUIET = 1;
  static final int CEMIT_NOHEADER = 1;
  static final int CHANNEL_SET = 1;
  static final int CHANNEL_CHARGE = 2;
  static final int CHANNEL_DESC = 4;
  static final int CHANNEL_LOCK = 8;
  static final int CHANNEL_OWNER = 16;
  static final int CHANNEL_JOIN = 32;
  static final int CHANNEL_TRANS = 64;
  static final int CHANNEL_RECV = 128;
  static final int CLIST_FULL = 1;
  static final int CWHO_ALL = 1;

  private ComsysCommands() {
    // static helpers, do not instantiate
  }

  // ---------------------------------------------------------------- shared checks

  /** {@code check_comsys}: false (and "Comsys disabled.") when it is off. */
  private static boolean checkEnabled(ExecutionContext ctx, Comsys comsys) {
    if (!comsys.enabled) {
      Notify.notify(ctx, ctx.getExecutor(), "Comsys disabled.");
      return false;
    }
    return true;
  }

  /** {@code find_channel}. */
  private static Channel findChannel(ExecutionContext ctx, Comsys comsys, String name) {
    Channel chp = comsys.channel(name);
    if (chp == null) {
      Notify.notify(ctx, ctx.getExecutor(), Comsys.NO_CHAN_MSG);
    }
    return chp;
  }

  /** {@code check_owned_channel}. */
  private static boolean checkOwned(ExecutionContext ctx, Channel chp) {
    MushObject player = ctx.getExecutor();
    if (!Comsys.commAll(ctx.database(), player) && !player.getDbRef().equals(chp.owner)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return false;
    }
    return true;
  }

  /** {@code check_comsys}, {@code find_channel} and {@code check_owned_channel}. */
  private static Channel ownedChannel(ExecutionContext ctx, Comsys comsys, String name) {
    if (!checkEnabled(ctx, comsys)) {
      return null;
    }
    Channel chp = findChannel(ctx, comsys, name);
    return chp != null && checkOwned(ctx, chp) ? chp : null;
  }

  private static void notify(ExecutionContext ctx, String msg) {
    Notify.notify(ctx, ctx.getExecutor(), msg);
  }

  // ---------------------------------------------------------------- administration

  /** {@code do_ccreate}. */
  @MushCommand(
      name = "@ccreate",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG)
  static void ccreate(ExecutionContext ctx, MushObject player, Database db, String name) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    if (!Comsys.commAll(db, player)) {
      notify(ctx, Matching.NOPERM_MESSAGE);
      return;
    }
    if (!Comsys.okChannelString(name, 20, true)) {
      notify(ctx, Comsys.NO_CHAN_MSG);
      return;
    }
    if (comsys.channel(name) != null) {
      notify(ctx, "That channel name is in use.");
      return;
    }
    comsys.create(name, player.getOwner());
    notify(ctx, "Channel " + name + " created.");
  }

  /** {@code do_cdestroy}. */
  @MushCommand(
      name = "@cdestroy",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG)
  static void cdestroy(ExecutionContext ctx, MushObject player, Database db, String name) {
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(ctx, comsys, name);
    if (chp == null) {
      return;
    }
    Comsys.message(
        ctx,
        chp,
        Lbuf.cap("Channel " + chp.name + " has been destroyed by " + player.getName() + "."),
        player);
    comsys.destroy(chp);
    notify(ctx, "Channel " + name + " destroyed.");
  }

  /** {@code do_channel}. */
  @MushCommand(
      name = "@channel",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG,
      switches = {
        @CommandSwitch(name = "charge", minLength = 1, key = CHANNEL_CHARGE),
        @CommandSwitch(name = "desc", minLength = 1, key = CHANNEL_DESC),
        @CommandSwitch(name = "lock", minLength = 1, key = CHANNEL_LOCK),
        @CommandSwitch(name = "owner", minLength = 1, key = CHANNEL_OWNER),
        @CommandSwitch(name = "set", minLength = 1, key = CHANNEL_SET),
        @CommandSwitch(name = "join", minLength = 1, key = CHANNEL_JOIN, multiple = true),
        @CommandSwitch(name = "transmit", minLength = 1, key = CHANNEL_TRANS, multiple = true),
        @CommandSwitch(name = "receive", minLength = 1, key = CHANNEL_RECV, multiple = true)
      })
  static void channel(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String arg) {
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(ctx, comsys, name);
    if (chp == null) {
      return;
    }
    if (key == 0 || (key & CHANNEL_SET) != 0) {
      boolean negate = arg.startsWith("!");
      if (negate) {
        arg = arg.substring(1);
      }
      int flag =
          switch (CLocale.toLower(arg)) {
            case "public" -> Channel.PUBLIC;
            case "loud" -> Channel.LOUD;
            case "p_join" -> Channel.P_JOIN;
            case "p_transmit" -> Channel.P_TRANS;
            case "p_receive" -> Channel.P_RECV;
            case "o_join" -> Channel.O_JOIN;
            case "o_transmit" -> Channel.O_TRANS;
            case "o_receive" -> Channel.O_RECV;
            default -> 0;
          };
      if (flag == 0) {
        notify(ctx, "That is not a valid channel flag name.");
        return;
      }
      if (negate) {
        chp.flags &= ~flag;
      } else {
        chp.flags |= flag;
      }
      notify(ctx, "Set.");
    } else if ((key & CHANNEL_LOCK) != 0) {
      if (!arg.isEmpty()) {
        Boolexp lock = Boolexp.parse(ctx, player, arg, false, m -> notify(ctx, m));
        if (lock == null) {
          notify(ctx, "I don't understand that key.");
          return;
        }
        if ((key & CHANNEL_JOIN) != 0) {
          chp.joinLock = lock;
        } else if ((key & CHANNEL_RECV) != 0) {
          chp.receiveLock = lock;
        } else if ((key & CHANNEL_TRANS) != 0) {
          chp.transmitLock = lock;
        } else {
          notify(ctx, "You must specify a valid lock type.");
          return;
        }
        notify(ctx, "Channel locked.");
      } else {
        if ((key & CHANNEL_JOIN) != 0) {
          chp.joinLock = null;
        } else if ((key & CHANNEL_RECV) != 0) {
          chp.receiveLock = null;
        } else if ((key & CHANNEL_TRANS) != 0) {
          chp.transmitLock = null;
        }
        notify(ctx, "Channel unlocked.");
      }
    } else if ((key & CHANNEL_OWNER) != 0) {
      MushObject owner = ObjectMatching.lookupPlayer(db, player, arg);
      if (MushObject.isGood(owner)) {
        chp.owner = owner.getOwner();
        notify(ctx, "Owner set.");
      } else {
        notify(ctx, "No such player.");
      }
    } else if ((key & CHANNEL_CHARGE) != 0) {
      int charge = CNumbers.atoi(arg, 0, arg.length());
      if (charge < 0 || charge > 32767) {
        notify(ctx, "That is not a reasonable cost.");
        return;
      }
      chp.charge = charge;
      notify(ctx, "Set.");
    } else if ((key & CHANNEL_DESC) != 0) {
      chp.description = arg.isEmpty() ? null : arg;
      notify(ctx, "Set.");
    } else {
      notify(ctx, "Invalid channel command.");
    }
  }

  /** {@code do_cboot}. C's {@code /quiet} is the one that tells the channel "has left". */
  @MushCommand(
      name = "@cboot",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = CBOOT_QUIET))
  static void cboot(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String victim) {
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(ctx, comsys, name);
    if (chp == null) {
      return;
    }
    MushObject thing = Matching.matchThing(ctx, victim);
    if (thing == null) {
      return;
    }
    if (chp.member(thing.getDbRef()) == null) {
      notify(ctx, "Your target is not on that channel.");
      return;
    }
    for (ChannelAlias cap : List.copyOf(comsys.aliasList(thing.getDbRef()))) {
      if (cap.channel == chp) {
        comsys.dropAlias(cap);
      }
    }
    notify(ctx, "You boot " + thing.getName() + " off channel " + chp.name + ".");
    Notify.notify(ctx, thing, player.getName() + " boots you off channel " + chp.name + ".");
    if ((key & CBOOT_QUIET) != 0) {
      comsys.removeFromChannel(ctx, thing, chp, false);
    } else {
      comsys.removeFromChannel(ctx, thing, chp, true);
      Comsys.message(
          ctx,
          chp,
          Lbuf.cap(
              "["
                  + chp.name
                  + "] "
                  + Comsys.cut(player.getName(), CBuffers.SBUF_SIZE - 1)
                  + " boots "
                  + thing.getName()
                  + " off the channel."),
          player);
    }
  }

  /** {@code do_cemit}. */
  @MushCommand(
      name = "@cemit",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG,
      switches = @CommandSwitch(name = "noheader", minLength = 1, key = CEMIT_NOHEADER))
  static void cemit(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String text) {
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(ctx, comsys, name);
    if (chp == null) {
      return;
    }
    String msg = (key & CEMIT_NOHEADER) != 0 ? text : Lbuf.cap("[" + chp.name + "] " + text);
    Comsys.message(ctx, chp, msg, player);
  }

  /** {@code do_cwho}. */
  @MushCommand(
      name = "@cwho",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.ONE_ARG,
      switches = @CommandSwitch(name = "all", minLength = 0, key = CWHO_ALL))
  static void cwho(ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(ctx, comsys, name);
    if (chp == null) {
      return;
    }
    int players = 0;
    int objects = 0;
    notify(ctx, "      Name                      Player?");
    boolean all = (key & CWHO_ALL) != 0;
    List<Channel.Member> members = all ? chp.who : List.of(chp.connected);
    for (Channel.Member wp : members) {
      MushObject x = db.get(wp.player);
      if (!all && Comsys.hidden(x) && !AttributeAccess.seeHidden(db, player)) {
        continue;
      }
      boolean isPlayer = Comsys.isPlayer(x);
      notify(
          ctx,
          String.format(
              Locale.ROOT,
              "%s  %-25s %7s",
              wp.listening ? "[on]" : "    ",
              x == null ? "" : x.getName(),
              isPlayer ? "Yes" : "No"));
      if (isPlayer) {
        players++;
      } else {
        objects++;
      }
    }
    notify(
        ctx,
        "Counted "
            + players
            + (players == 1 ? " player" : " players")
            + " and "
            + objects
            + (objects == 1 ? " object" : " objects")
            + " on channel "
            + chp.name
            + ".");
  }

  /** {@code do_clist}. */
  @MushCommand(
      name = "@clist",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.ONE_ARG,
      switches = @CommandSwitch(name = "full", minLength = 0, key = CLIST_FULL))
  static void clist(ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    Comsys comsys = Comsys.of(db);
    if (name != null && !name.isEmpty()) {
      Channel chp = findChannel(ctx, comsys, name);
      if (chp == null || !checkOwned(ctx, chp)) {
        return;
      }
      notify(ctx, chp.name);
      StringBuilder flags = new StringBuilder("Flags:");
      appendIf(flags, chp, Channel.PUBLIC, " Public");
      appendIf(flags, chp, Channel.LOUD, " Loud");
      appendIf(flags, chp, Channel.P_JOIN, " P_Join");
      appendIf(flags, chp, Channel.P_RECV, " P_Receive");
      appendIf(flags, chp, Channel.P_TRANS, " P_Transmit");
      appendIf(flags, chp, Channel.O_JOIN, " O_Join");
      appendIf(flags, chp, Channel.O_RECV, " O_Receive");
      appendIf(flags, chp, Channel.O_TRANS, " O_Transmit");
      notify(ctx, flags.toString());
      notify(ctx, Lbuf.cap("Join Lock: " + unparse(ctx, player, chp.joinLock)));
      notify(ctx, Lbuf.cap("Transmit Lock: " + unparse(ctx, player, chp.transmitLock)));
      notify(ctx, Lbuf.cap("Receive Lock: " + unparse(ctx, player, chp.receiveLock)));
      if (chp.description != null) {
        notify(ctx, Lbuf.cap("Description: " + chp.description));
      }
      return;
    }
    boolean full = (key & CLIST_FULL) != 0;
    if (full) {
      notify(ctx, "Channel              Flags     Locks  Charge  Balance  Users  Messages  Owner");
    } else {
      notify(ctx, "Channel              Owner              Description");
    }
    boolean commAll = Comsys.commAll(db, player);
    int count = 0;
    for (Channel chp : comsys.channelsInOrder()) {
      if ((chp.flags & Channel.PUBLIC) == 0 && !commAll && !chp.owner.equals(player.getDbRef())) {
        continue;
      }
      if (full) {
        notify(
            ctx,
            String.format(
                Locale.ROOT,
                "%-20s %c%c%c%c%c%c%c%c  %c%c%c    %6d  %7d  %5d  %8d  #%d",
                chp.name,
                flag(chp, Channel.PUBLIC, 'P'),
                flag(chp, Channel.LOUD, 'L'),
                flag(chp, Channel.P_JOIN, 'J'),
                flag(chp, Channel.P_TRANS, 'X'),
                flag(chp, Channel.P_RECV, 'R'),
                flag(chp, Channel.O_JOIN, 'j'),
                flag(chp, Channel.O_TRANS, 'x'),
                flag(chp, Channel.O_RECV, 'r'),
                chp.joinLock != null ? 'J' : '-',
                chp.transmitLock != null ? 'X' : '-',
                chp.receiveLock != null ? 'R' : '-',
                chp.charge,
                chp.chargeCollected,
                chp.who.size(),
                chp.messagesSent,
                chp.owner.number()));
      } else {
        MushObject owner = db.get(chp.owner);
        notify(
            ctx,
            Lbuf.cap(
                String.format(
                    Locale.ROOT,
                    "%-20s %-18s %-38.38s",
                    chp.name,
                    owner == null ? "" : owner.getName(),
                    chp.description != null ? chp.description : " ")));
      }
      count++;
    }
    String are = count == 1 ? "is" : "are";
    String channels = count == 1 ? "channel" : "channels";
    notify(
        ctx, "There " + are + " " + count + " " + channels + (commAll ? "." : " visible to you."));
  }

  private static void appendIf(StringBuilder out, Channel chp, int flag, String text) {
    if ((chp.flags & flag) != 0) {
      out.append(text);
    }
  }

  private static char flag(Channel chp, int flag, char letter) {
    return (chp.flags & flag) != 0 ? letter : '-';
  }

  /** {@code unparse_boolexp(player, lock)}. */
  private static String unparse(ExecutionContext ctx, MushObject player, Boolexp lock) {
    return Boolexp.unparseExamine(
        ctx.database(), lock, ref -> Looking.unparseObject(ctx, player, ref, false));
  }

  // ---------------------------------------------------------------- player commands

  /** {@code do_addcom}. */
  @MushCommand(
      name = "addcom",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.TWO_ARG | CallSequence.ARGV)
  static void addcom(
      ExecutionContext ctx, MushObject player, Database db, String alias, List<String> args) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    if (args.isEmpty()) {
      notify(ctx, "You need to specify a channel.");
      return;
    }
    comsys.join(ctx, player, args.get(0), alias, args.size() < 2 ? null : args.get(1));
  }

  /** {@code do_delcom}. */
  @MushCommand(name = "delcom", perms = CommandAccess.NO_SLAVE, callSequence = CallSequence.ONE_ARG)
  static void delcom(ExecutionContext ctx, MushObject player, Database db, String alias) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    ChannelAlias cap = comsys.alias(player.getDbRef(), alias);
    if (cap == null) {
      notify(ctx, "No such channel alias.");
      return;
    }
    Channel chp = cap.channel;
    comsys.dropAlias(cap);
    boolean another = false;
    for (ChannelAlias other : comsys.aliasList(player.getDbRef())) {
      if (other.channel == chp) {
        another = true;
        break;
      }
    }
    if (another) {
      notify(ctx, "You remove the alias '" + alias + "' for channel " + chp.name + ".");
    } else {
      notify(ctx, "You leave channel " + chp.name + ".");
      comsys.removeFromChannel(ctx, player, chp, false);
    }
  }

  /** {@code do_clearcom}. */
  @MushCommand(name = "clearcom", perms = CommandAccess.NO_SLAVE)
  static void clearcom(ExecutionContext ctx, MushObject player, Database db) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    notify(ctx, "You remove yourself from all channels.");
    comsys.clear(ctx, player);
  }

  /** {@code do_comtitle}. */
  @MushCommand(
      name = "comtitle",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.TWO_ARG)
  static void comtitle(
      ExecutionContext ctx, MushObject player, Database db, String alias, String title) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    ChannelAlias cap = comsys.alias(player.getDbRef(), alias);
    if (cap == null) {
      notify(ctx, "No such channel alias.");
      return;
    }
    if (title == null || title.isEmpty()) {
      cap.title = null;
      notify(ctx, "Title cleared on channel " + cap.channel.name + ".");
      return;
    }
    cap.title = Comsys.mungeTitle(title);
    notify(ctx, Lbuf.cap("Title set to '" + cap.title + "' on channel " + cap.channel.name + "."));
  }

  /** {@code do_comlist}. */
  @MushCommand(name = "comlist", perms = CommandAccess.NO_SLAVE)
  static void comlist(ExecutionContext ctx, MushObject player, Database db) {
    Comsys comsys = Comsys.of(db);
    if (!checkEnabled(ctx, comsys)) {
      return;
    }
    List<ChannelAlias> list = comsys.aliasList(player.getDbRef());
    if (list.isEmpty()) {
      notify(ctx, "You are not on any channels.");
      return;
    }
    notify(ctx, "Alias      Channel              Title");
    for (ChannelAlias cap : list) {
      notify(
          ctx,
          String.format(
              Locale.ROOT,
              "%-10s %-20s %-40.40s  %s",
              cap.alias,
              cap.channel.name,
              cap.title != null ? cap.title : " ".repeat(40),
              Comsys.isListening(player.getDbRef(), cap.channel) ? "[on]" : " "));
    }
    int count = list.size();
    notify(ctx, "You have " + count + " channel " + (count == 1 ? "alias" : "aliases") + ".");
  }

  /** {@code do_allcom}: like typing {@code <alias> <arg>} for each alias (no enabled check). */
  @MushCommand(name = "allcom", perms = CommandAccess.NO_SLAVE, callSequence = CallSequence.ONE_ARG)
  static void allcom(ExecutionContext ctx, MushObject player, Database db, String action) {
    Comsys comsys = Comsys.of(db);
    List<ChannelAlias> list = comsys.aliasList(player.getDbRef());
    if (list.isEmpty()) {
      notify(ctx, "You are not on any channels.");
      return;
    }
    for (ChannelAlias cap : List.copyOf(list)) {
      comsys.process(ctx, player, action == null ? "" : action, cap);
    }
  }
}
