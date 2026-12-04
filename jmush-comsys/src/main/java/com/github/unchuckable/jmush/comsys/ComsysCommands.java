package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandCall;
import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.command.CommandHandler;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.command.Switch;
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

  static List<CommandEntry> all() {
    int noSlaveGuest = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST;
    return List.of(
        entry(
            "@cboot",
            noSlaveGuest,
            CallSequence.TWO_ARG,
            ComsysCommands::cboot,
            Switch.of("quiet", 1, CBOOT_QUIET)),
        entry("@ccreate", noSlaveGuest, CallSequence.ONE_ARG, ComsysCommands::ccreate),
        entry("@cdestroy", noSlaveGuest, CallSequence.ONE_ARG, ComsysCommands::cdestroy),
        entry(
            "@cemit",
            noSlaveGuest,
            CallSequence.TWO_ARG,
            ComsysCommands::cemit,
            Switch.of("noheader", 1, CEMIT_NOHEADER)),
        entry(
            "@channel",
            noSlaveGuest,
            CallSequence.TWO_ARG,
            ComsysCommands::channel,
            Switch.of("charge", 1, CHANNEL_CHARGE),
            Switch.of("desc", 1, CHANNEL_DESC),
            Switch.of("lock", 1, CHANNEL_LOCK),
            Switch.of("owner", 1, CHANNEL_OWNER),
            Switch.of("set", 1, CHANNEL_SET),
            Switch.of("join", 1, CHANNEL_JOIN | Switch.MULTIPLE),
            Switch.of("transmit", 1, CHANNEL_TRANS | Switch.MULTIPLE),
            Switch.of("receive", 1, CHANNEL_RECV | Switch.MULTIPLE)),
        entry(
            "@clist",
            CommandAccess.NO_SLAVE,
            CallSequence.ONE_ARG,
            ComsysCommands::clist,
            Switch.of("full", 0, CLIST_FULL)),
        entry(
            "@cwho",
            CommandAccess.NO_SLAVE,
            CallSequence.ONE_ARG,
            ComsysCommands::cwho,
            Switch.of("all", 0, CWHO_ALL)),
        entry(
            "addcom",
            CommandAccess.NO_SLAVE,
            CallSequence.TWO_ARG | CallSequence.ARGV,
            ComsysCommands::addcom),
        entry("allcom", CommandAccess.NO_SLAVE, CallSequence.ONE_ARG, ComsysCommands::allcom),
        entry("comlist", CommandAccess.NO_SLAVE, CallSequence.NO_ARGS, ComsysCommands::comlist),
        entry("comtitle", CommandAccess.NO_SLAVE, CallSequence.TWO_ARG, ComsysCommands::comtitle),
        entry("clearcom", CommandAccess.NO_SLAVE, CallSequence.NO_ARGS, ComsysCommands::clearcom),
        entry("delcom", CommandAccess.NO_SLAVE, CallSequence.ONE_ARG, ComsysCommands::delcom));
  }

  private static CommandEntry entry(
      String name, int perms, int callSequence, CommandHandler handler, Switch... switches) {
    return CommandEntry.builder()
        .name(name)
        .perms(perms)
        .callSequence(callSequence)
        .switches(List.of(switches))
        .handler(handler)
        .build();
  }

  // ---------------------------------------------------------------- shared checks

  /** {@code check_comsys}: false (and "Comsys disabled.") when it is off. */
  private static boolean checkEnabled(CommandCall call, Comsys comsys) {
    if (!comsys.enabled) {
      Notify.notify(call.ctx(), call.player(), "Comsys disabled.");
      return false;
    }
    return true;
  }

  /** {@code find_channel}. */
  private static Channel findChannel(CommandCall call, Comsys comsys, String name) {
    Channel chp = comsys.channel(name);
    if (chp == null) {
      Notify.notify(call.ctx(), call.player(), Comsys.NO_CHAN_MSG);
    }
    return chp;
  }

  /** {@code check_owned_channel}. */
  private static boolean checkOwned(CommandCall call, Channel chp) {
    MushObject player = call.player();
    if (!Comsys.commAll(call.ctx().database(), player) && !player.getDbRef().equals(chp.owner)) {
      Notify.notify(call.ctx(), player, Comsys.NOPERM_MESSAGE);
      return false;
    }
    return true;
  }

  /** {@code check_comsys}, {@code find_channel} and {@code check_owned_channel}. */
  private static Channel ownedChannel(CommandCall call, Comsys comsys, String name) {
    if (!checkEnabled(call, comsys)) {
      return null;
    }
    Channel chp = findChannel(call, comsys, name);
    return chp != null && checkOwned(call, chp) ? chp : null;
  }

  private static void notify(CommandCall call, String msg) {
    Notify.notify(call.ctx(), call.player(), msg);
  }

  // ---------------------------------------------------------------- administration

  /** {@code do_ccreate}. */
  static void ccreate(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    MushObject player = call.player();
    if (!Comsys.commAll(call.ctx().database(), player)) {
      notify(call, Comsys.NOPERM_MESSAGE);
      return;
    }
    String name = call.arg1();
    if (!Comsys.okChannelString(name, 20, true)) {
      notify(call, Comsys.NO_CHAN_MSG);
      return;
    }
    if (comsys.channel(name) != null) {
      notify(call, "That channel name is in use.");
      return;
    }
    comsys.create(name, player.getOwner());
    notify(call, "Channel " + name + " created.");
  }

  /** {@code do_cdestroy}. */
  static void cdestroy(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    Channel chp = ownedChannel(call, comsys, call.arg1());
    if (chp == null) {
      return;
    }
    Comsys.message(
        call.ctx(),
        chp,
        Lbuf.cap("Channel " + chp.name + " has been destroyed by " + call.player().getName() + "."),
        call.player());
    comsys.destroy(chp);
    notify(call, "Channel " + call.arg1() + " destroyed.");
  }

  /** {@code do_channel}. */
  static void channel(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(call, comsys, call.arg1());
    if (chp == null) {
      return;
    }
    int key = call.key();
    String arg = call.arg2();
    if (key == 0 || (key & CHANNEL_SET) != 0) {
      boolean negate = arg.startsWith("!");
      if (negate) {
        arg = arg.substring(1);
      }
      int flag =
          switch (arg.toLowerCase(Locale.ROOT)) {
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
        notify(call, "That is not a valid channel flag name.");
        return;
      }
      if (negate) {
        chp.flags &= ~flag;
      } else {
        chp.flags |= flag;
      }
      notify(call, "Set.");
    } else if ((key & CHANNEL_LOCK) != 0) {
      if (!arg.isEmpty()) {
        Boolexp lock = Boolexp.parse(ctx, call.player(), arg, false, m -> notify(call, m));
        if (lock == null) {
          notify(call, "I don't understand that key.");
          return;
        }
        if ((key & CHANNEL_JOIN) != 0) {
          chp.joinLock = lock;
        } else if ((key & CHANNEL_RECV) != 0) {
          chp.receiveLock = lock;
        } else if ((key & CHANNEL_TRANS) != 0) {
          chp.transmitLock = lock;
        } else {
          notify(call, "You must specify a valid lock type.");
          return;
        }
        notify(call, "Channel locked.");
      } else {
        if ((key & CHANNEL_JOIN) != 0) {
          chp.joinLock = null;
        } else if ((key & CHANNEL_RECV) != 0) {
          chp.receiveLock = null;
        } else if ((key & CHANNEL_TRANS) != 0) {
          chp.transmitLock = null;
        }
        notify(call, "Channel unlocked.");
      }
    } else if ((key & CHANNEL_OWNER) != 0) {
      MushObject owner = ObjectMatching.lookupPlayer(db, call.player(), arg);
      if (MushObject.isGood(owner)) {
        chp.owner = owner.getOwner();
        notify(call, "Owner set.");
      } else {
        notify(call, "No such player.");
      }
    } else if ((key & CHANNEL_CHARGE) != 0) {
      int charge = CNumbers.atoi(arg, 0, arg.length());
      if (charge < 0 || charge > 32767) {
        notify(call, "That is not a reasonable cost.");
        return;
      }
      chp.charge = charge;
      notify(call, "Set.");
    } else if ((key & CHANNEL_DESC) != 0) {
      chp.description = arg.isEmpty() ? null : arg;
      notify(call, "Set.");
    } else {
      notify(call, "Invalid channel command.");
    }
  }

  /** {@code do_cboot}. C's {@code /quiet} is the one that tells the channel "has left". */
  static void cboot(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Comsys comsys = Comsys.of(ctx.database());
    Channel chp = ownedChannel(call, comsys, call.arg1());
    if (chp == null) {
      return;
    }
    MushObject thing = Matching.matchThing(ctx, call.arg2());
    if (thing == null) {
      return;
    }
    if (chp.member(thing.getDbRef()) == null) {
      notify(call, "Your target is not on that channel.");
      return;
    }
    for (ChannelAlias cap : List.copyOf(comsys.aliasList(thing.getDbRef()))) {
      if (cap.channel == chp) {
        comsys.dropAlias(cap);
      }
    }
    MushObject player = call.player();
    notify(call, "You boot " + thing.getName() + " off channel " + chp.name + ".");
    Notify.notify(ctx, thing, player.getName() + " boots you off channel " + chp.name + ".");
    if ((call.key() & CBOOT_QUIET) != 0) {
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
                  + Comsys.cut(player.getName(), Comsys.SBUF_SIZE - 1)
                  + " boots "
                  + thing.getName()
                  + " off the channel."),
          player);
    }
  }

  /** {@code do_cemit}. */
  static void cemit(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    Channel chp = ownedChannel(call, comsys, call.arg1());
    if (chp == null) {
      return;
    }
    String msg =
        (call.key() & CEMIT_NOHEADER) != 0
            ? call.arg2()
            : Lbuf.cap("[" + chp.name + "] " + call.arg2());
    Comsys.message(call.ctx(), chp, msg, call.player());
  }

  /** {@code do_cwho}. */
  static void cwho(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    Comsys comsys = Comsys.of(db);
    Channel chp = ownedChannel(call, comsys, call.arg1());
    if (chp == null) {
      return;
    }
    MushObject player = call.player();
    int players = 0;
    int objects = 0;
    notify(call, "      Name                      Player?");
    boolean all = (call.key() & CWHO_ALL) != 0;
    List<Channel.Member> members = all ? chp.who : List.of(chp.connected);
    for (Channel.Member wp : members) {
      MushObject x = db.get(wp.player);
      if (!all && Comsys.hidden(x) && !AttributeAccess.seeHidden(db, player)) {
        continue;
      }
      boolean isPlayer = Comsys.isPlayer(x);
      notify(
          call,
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
        call,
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
  static void clist(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    Comsys comsys = Comsys.of(db);
    MushObject player = call.player();
    String name = call.arg1();
    if (name != null && !name.isEmpty()) {
      Channel chp = findChannel(call, comsys, name);
      if (chp == null || !checkOwned(call, chp)) {
        return;
      }
      notify(call, chp.name);
      StringBuilder flags = new StringBuilder("Flags:");
      appendIf(flags, chp, Channel.PUBLIC, " Public");
      appendIf(flags, chp, Channel.LOUD, " Loud");
      appendIf(flags, chp, Channel.P_JOIN, " P_Join");
      appendIf(flags, chp, Channel.P_RECV, " P_Receive");
      appendIf(flags, chp, Channel.P_TRANS, " P_Transmit");
      appendIf(flags, chp, Channel.O_JOIN, " O_Join");
      appendIf(flags, chp, Channel.O_RECV, " O_Receive");
      appendIf(flags, chp, Channel.O_TRANS, " O_Transmit");
      notify(call, flags.toString());
      notify(call, Lbuf.cap("Join Lock: " + unparse(ctx, player, chp.joinLock)));
      notify(call, Lbuf.cap("Transmit Lock: " + unparse(ctx, player, chp.transmitLock)));
      notify(call, Lbuf.cap("Receive Lock: " + unparse(ctx, player, chp.receiveLock)));
      if (chp.description != null) {
        notify(call, Lbuf.cap("Description: " + chp.description));
      }
      return;
    }
    boolean full = (call.key() & CLIST_FULL) != 0;
    if (full) {
      notify(call, "Channel              Flags     Locks  Charge  Balance  Users  Messages  Owner");
    } else {
      notify(call, "Channel              Owner              Description");
    }
    boolean commAll = Comsys.commAll(db, player);
    int count = 0;
    for (Channel chp : comsys.channelsInOrder()) {
      if ((chp.flags & Channel.PUBLIC) == 0 && !commAll && !chp.owner.equals(player.getDbRef())) {
        continue;
      }
      if (full) {
        notify(
            call,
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
            call,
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
        call, "There " + are + " " + count + " " + channels + (commAll ? "." : " visible to you."));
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
  static void addcom(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    List<String> args = call.args();
    if (args.isEmpty()) {
      notify(call, "You need to specify a channel.");
      return;
    }
    comsys.join(
        call.ctx(), call.player(), args.get(0), call.arg1(), args.size() < 2 ? null : args.get(1));
  }

  /** {@code do_delcom}. */
  static void delcom(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Comsys comsys = Comsys.of(ctx.database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    MushObject player = call.player();
    ChannelAlias cap = comsys.alias(player.getDbRef(), call.arg1());
    if (cap == null) {
      notify(call, "No such channel alias.");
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
      notify(call, "You remove the alias '" + call.arg1() + "' for channel " + chp.name + ".");
    } else {
      notify(call, "You leave channel " + chp.name + ".");
      comsys.removeFromChannel(ctx, player, chp, false);
    }
  }

  /** {@code do_clearcom}. */
  static void clearcom(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    notify(call, "You remove yourself from all channels.");
    comsys.clear(call.ctx(), call.player());
  }

  /** {@code do_comtitle}. */
  static void comtitle(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    ChannelAlias cap = comsys.alias(call.player().getDbRef(), call.arg1());
    if (cap == null) {
      notify(call, "No such channel alias.");
      return;
    }
    String title = call.arg2();
    if (title == null || title.isEmpty()) {
      cap.title = null;
      notify(call, "Title cleared on channel " + cap.channel.name + ".");
      return;
    }
    cap.title = Comsys.mungeTitle(title);
    notify(call, Lbuf.cap("Title set to '" + cap.title + "' on channel " + cap.channel.name + "."));
  }

  /** {@code do_comlist}. */
  static void comlist(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    if (!checkEnabled(call, comsys)) {
      return;
    }
    MushObject player = call.player();
    List<ChannelAlias> list = comsys.aliasList(player.getDbRef());
    if (list.isEmpty()) {
      notify(call, "You are not on any channels.");
      return;
    }
    notify(call, "Alias      Channel              Title");
    for (ChannelAlias cap : list) {
      notify(
          call,
          String.format(
              Locale.ROOT,
              "%-10s %-20s %-40.40s  %s",
              cap.alias,
              cap.channel.name,
              cap.title != null ? cap.title : " ".repeat(40),
              Comsys.isListening(player.getDbRef(), cap.channel) ? "[on]" : " "));
    }
    int count = list.size();
    notify(call, "You have " + count + " channel " + (count == 1 ? "alias" : "aliases") + ".");
  }

  /** {@code do_allcom}: like typing {@code <alias> <arg>} for each alias (no enabled check). */
  static void allcom(CommandCall call) {
    Comsys comsys = Comsys.of(call.ctx().database());
    MushObject player = call.player();
    List<ChannelAlias> list = comsys.aliasList(player.getDbRef());
    if (list.isEmpty()) {
      notify(call, "You are not on any channels.");
      return;
    }
    for (ChannelAlias cap : List.copyOf(list)) {
      comsys.process(call.ctx(), player, call.arg1() == null ? "" : call.arg1(), cap);
    }
  }
}
