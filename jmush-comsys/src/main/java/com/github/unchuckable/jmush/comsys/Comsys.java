package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.PatchAttributes;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.AttributeHooks;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Html;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One game's comsys: {@code comsys.c}'s channels, aliases and per-player alias lists, and the
 * operations its commands, {@code cwho()} and hooks share. Kept on the database ({@code
 * db.extension(Comsys.class)}).
 *
 * <p>Where C walks its channel hash table (channel listings, connect announcements), jmush goes
 * through the channels alphabetically: C's hash order is arbitrary, set by the table size at the
 * last startup and by lookup history -- a listed divergence.
 */
final class Comsys {

  static final String NO_CHAN_MSG = "That is not a valid channel name.";

  /** The listing order of channels (see the class javadoc). */
  static final Comparator<Channel> ALPHABETICAL =
      Comparator.comparing((Channel c) -> c.name, String.CASE_INSENSITIVE_ORDER)
          .thenComparing(c -> c.name);

  final boolean enabled;
  final String publicChannel;
  final String guestsChannel;
  final String publicAlias;
  final String guestsAlias;

  /**
   * {@code COMSYS_BUG}'s {@code comsys_bug}: the object whose {@code COMSYSHOOK} every channel
   * message evaluates; -1 for none (the patch off).
   */
  int bugObject = -1;

  /**
   * {@code NEWBIE_CHANNEL}'s {@code newbie_channel}: the channel new players join besides the
   * public one; empty for none (the patch off).
   */
  String newbieChannel = "";

  /** {@code newbie_calias}: new players' alias for {@link #newbieChannel}. */
  String newbieAlias = "";

  /** {@code comsys_htab}: by exact name. */
  private final Map<String, Channel> channels = new HashMap<>();

  /** {@code calias_htab}: by {@link ChannelAlias#key}. */
  private final Map<String, ChannelAlias> aliases = new HashMap<>();

  /** {@code comlist_htab}: each player's aliases, newest first. */
  private final Map<DbRef, List<ChannelAlias>> aliasLists = new HashMap<>();

  Comsys(
      boolean enabled,
      String publicChannel,
      String guestsChannel,
      String publicAlias,
      String guestsAlias) {
    this.enabled = enabled;
    this.publicChannel = publicChannel;
    this.guestsChannel = guestsChannel;
    this.publicAlias = publicAlias;
    this.guestsAlias = guestsAlias;
  }

  static Comsys of(Database db) {
    return db.extension(Comsys.class);
  }

  Channel channel(String name) {
    return channels.get(name);
  }

  ChannelAlias alias(DbRef player, String alias) {
    return aliases.get(ChannelAlias.key(player, alias));
  }

  /** The players with aliases. */
  Set<DbRef> aliasPlayers() {
    return aliasLists.keySet();
  }

  List<ChannelAlias> aliasList(DbRef player) {
    List<ChannelAlias> list = aliasLists.get(player);
    return list == null ? List.of() : list;
  }

  /** Every channel, in listing order. */
  List<Channel> channelsInOrder() {
    List<Channel> list = new ArrayList<>(channels.values());
    list.sort(ALPHABETICAL);
    return list;
  }

  // ---------------------------------------------------------------- predicates

  /** {@code Comm_All}: the COMM_ALL power, or Wizard. */
  static boolean commAll(Database db, MushObject x) {
    return x.hasPower(Power.COMM_ALL) || AttributeAccess.isWizard(db, x);
  }

  static boolean isPlayer(MushObject x) {
    return x != null && x.getType() == ObjectType.PLAYER;
  }

  static boolean connected(MushObject x) {
    return x != null && x.hasFlag(Flag.CONNECTED);
  }

  /** {@code Hidden}: DARK. */
  static boolean hidden(MushObject x) {
    return x != null && x.hasFlag(Flag.DARK);
  }

  /** {@code !isPlayer(x) || (Connected(x) && !Hidden(x))}: whether joins and leaves are told. */
  static boolean announced(MushObject x) {
    return !isPlayer(x) || (connected(x) && !hidden(x));
  }

  /**
   * {@code ok_channel_string}: non-empty, shorter than {@code maxlen}, no Ansi.ESC (nor spaces).
   */
  static boolean okChannelString(String s, int maxlen, boolean spacesOk) {
    if (s == null || s.isEmpty() || s.length() > maxlen - 1) {
      return false;
    }
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == Ansi.ESC || (!spacesOk && CLocale.isSpace(c))) {
        return false;
      }
    }
    return true;
  }

  /** {@code safe_copy_str(s, buf, &p, max)} into an empty buffer: the first {@code max}. */
  static String cut(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max);
  }

  /** {@code munge_comtitle}: a colored title is closed with a reset. */
  static String mungeTitle(String title) {
    if (title.indexOf(Ansi.ESC) >= 0) {
      return cut(cut(title, CBuffers.MBUF_SIZE - 5) + Ansi.NORMAL, CBuffers.MBUF_SIZE - 1);
    }
    return cut(title, CBuffers.MBUF_SIZE - 1);
  }

  /** {@code ok_chanperms}: by the type's flag, else the lock, evaluated for the owner. */
  static boolean okPerms(
      ExecutionContext ctx, MushObject player, Channel chp, int pflag, int oflag, Boolexp lock) {
    Database db = ctx.database();
    if (commAll(db, player)) {
      return true;
    }
    switch (player.getType()) {
      case PLAYER -> {
        if ((chp.flags & pflag) != 0) {
          return true;
        }
      }
      case THING -> {
        if ((chp.flags & oflag) != 0) {
          return true;
        }
      }
      default -> {
        return false;
      }
    }
    if (lock == null) {
      return false;
    }
    MushObject owner = db.get(chp.owner);
    return owner != null && Locks.eval(ctx, player, owner, owner, lock);
  }

  static boolean okJoin(ExecutionContext ctx, MushObject player, Channel chp) {
    return okPerms(ctx, player, chp, Channel.P_JOIN, Channel.O_JOIN, chp.joinLock);
  }

  static boolean okReceive(ExecutionContext ctx, MushObject player, Channel chp) {
    return okPerms(ctx, player, chp, Channel.P_RECV, Channel.O_RECV, chp.receiveLock);
  }

  static boolean okTransmit(ExecutionContext ctx, MushObject player, Channel chp) {
    return okPerms(ctx, player, chp, Channel.P_TRANS, Channel.O_TRANS, chp.transmitLock);
  }

  /** {@code is_listenchannel}: listening, as of the last {@code update_comwho}. */
  static boolean isListening(DbRef player, Channel chp) {
    for (Channel.Member m : chp.connected) {
      if (m.player.equals(player)) {
        return m.listening;
      }
    }
    return false;
  }

  // ---------------------------------------------------------------- channel structure

  /** {@code update_comwho}. */
  static void updateConnected(Database db, Channel chp) {
    List<Channel.Member> list = new ArrayList<>();
    for (Channel.Member m : chp.who) {
      MushObject x = db.get(m.player);
      if (!isPlayer(x) || connected(x)) {
        list.add(m);
      }
    }
    chp.connected = list.toArray(new Channel.Member[0]);
  }

  /**
   * {@code com_message}: {@code msg} to every listening member that may receive -- players directly
   * (with the NOSPOOF tag, HTML-escaped for HTML players), objects as if heard from {@code cause}.
   */
  static void message(ExecutionContext ctx, Channel chp, String msg, MushObject cause) {
    Database db = ctx.database();
    CommandState state = ctx.command();
    chp.messagesSent++;
    String tagged = null;
    String html = null;
    String htmlTagged = null;
    for (Channel.Member m : chp.connected) {
      MushObject target = db.get(m.player);
      if (!m.listening || target == null || !okReceive(ctx, target, chp)) {
        continue;
      }
      if (isPlayer(target)) {
        boolean nospoof =
            target.hasFlag(Flag.NOSPOOF)
                && target != cause
                && !target.getDbRef().equals(state.currentEnactor())
                && !target.getDbRef().equals(state.currentPlayer());
        String shown;
        if (nospoof) {
          if (tagged == null) {
            tagged = nospoof(db, state, cause, msg);
          }
          if (target.hasFlag(Flag.HTML)) {
            if (htmlTagged == null) {
              htmlTagged = Lbuf.cap(Html.escape(tagged));
            }
            shown = htmlTagged;
          } else {
            shown = tagged;
          }
        } else if (target.hasFlag(Flag.HTML)) {
          if (html == null) {
            html = Lbuf.cap(Html.escape(msg));
          }
          shown = html;
        } else {
          shown = msg;
        }
        // raw_notify
        if (!shown.isEmpty()) {
          state.notify(target.getDbRef(), shown);
        }
      } else {
        Notify.notifyWithCause(ctx, target, cause, msg);
      }
    }
    Comsys comsys = of(db);
    if (comsys != null && comsys.bugObject >= 0) {
      // COMSYS_BUG: %0 the channel, %1 the line as members get it (production-verified: e.g.
      // "[Spam] Zim says, \"yay!\"", join/leave/connect lines too; production's own hook passes
      // %0-%3 on, so the patch may give two more arguments -- unknown, none given here). Guesses:
      // after the members got it, the speaker as enactor.
      AttributeHooks.call(
          ctx,
          comsys.bugObject,
          PatchAttributes.COMSYSHOOK,
          cause,
          List.of(Value.of(chp.name), Value.of(msg)));
    }
  }

  /** {@code com_message}'s NOSPOOF tag: {@code [Name(#n){Owner}<-(#n)] }. */
  private static String nospoof(Database db, CommandState state, MushObject cause, String msg) {
    StringBuilder out = new StringBuilder(msg.length() + 40);
    out.append('[').append(cause.getName()).append("(#").append(cause.getDbRef().number());
    out.append(')');
    if (!cause.getDbRef().equals(cause.getOwner())) {
      MushObject owner = db.get(cause.getOwner());
      out.append('{').append(owner == null ? "" : owner.getName()).append('}');
    }
    if (!cause.getDbRef().equals(state.currentEnactor())) {
      out.append("<-(#").append(cause.getDbRef().number()).append(')');
    }
    out.append("] ");
    Lbuf.appendSafeStr(out, msg);
    return out.toString();
  }

  /**
   * {@code remove_from_channel}: off the member list, and "has left" told unless {@code quiet}. C's
   * last-member shortcut frees the list without rebuilding {@code connect_who} (which then points
   * at freed memory) and tells no one; jmush rebuilds it and tells no one either.
   */
  void removeFromChannel(ExecutionContext ctx, MushObject player, Channel chp, boolean quiet) {
    if (chp.who.isEmpty()) {
      return;
    }
    if (chp.who.size() == 1) {
      chp.who.clear();
      chp.connected = new Channel.Member[0];
      return;
    }
    chp.who.removeIf(m -> m.player.equals(player.getDbRef()));
    updateConnected(ctx.database(), chp);
    if (!quiet && announced(player)) {
      message(
          ctx, chp, "[" + chp.name + "] " + player.getName() + " has left this channel.", player);
    }
  }

  /** {@code clear_chan_alias} plus {@code zorch_alias_from_list}. */
  void dropAlias(ChannelAlias cap) {
    aliases.remove(ChannelAlias.key(cap.player, cap.alias));
    List<ChannelAlias> list = aliasLists.get(cap.player);
    if (list != null) {
      list.remove(cap);
      if (list.isEmpty()) {
        aliasLists.remove(cap.player);
      }
    }
  }

  // ---------------------------------------------------------------- operations

  /** Forgets every channel and alias, before a saved state is loaded. */
  void reset() {
    channels.clear();
    aliases.clear();
    aliasLists.clear();
  }

  /** Puts a saved alias back, at the end of its player's list (which is saved newest first). */
  void restoreAlias(ChannelAlias cap) {
    aliases.put(ChannelAlias.key(cap.player, cap.alias), cap);
    aliasLists.computeIfAbsent(cap.player, k -> new ArrayList<>()).add(cap);
  }

  /** {@code do_ccreate}'s creation, without its checks and message. */
  Channel create(String name, DbRef owner) {
    Channel chp = new Channel(name, owner);
    channels.put(name, chp);
    return chp;
  }

  /** {@code do_cdestroy}'s removal: every alias to it, then the channel. */
  void destroy(Channel chp) {
    for (ChannelAlias cap : new ArrayList<>(aliases.values())) {
      if (cap.channel == chp) {
        dropAlias(cap);
      }
    }
    channels.remove(chp.name);
  }

  /** {@code join_channel}. */
  void join(
      ExecutionContext ctx, MushObject player, String channelName, String alias, String title) {
    if (!okChannelString(alias, 10, false)) {
      Notify.notify(ctx, player, "That is not a valid channel alias.");
      return;
    }
    if (alias(player.getDbRef(), alias) != null) {
      Notify.notify(ctx, player, "You are already using that channel alias.");
      return;
    }
    Channel chp = channel(channelName);
    if (chp == null) {
      Notify.notify(ctx, player, NO_CHAN_MSG);
      return;
    }
    boolean hasJoined = chp.member(player.getDbRef()) != null;
    if (!hasJoined && !okJoin(ctx, player, chp)) {
      Notify.notify(ctx, player, "You cannot join that channel.");
      return;
    }
    ChannelAlias cap =
        new ChannelAlias(
            player.getDbRef(),
            alias,
            title != null && !title.isEmpty() ? mungeTitle(title) : null,
            chp);
    aliases.put(ChannelAlias.key(cap.player, alias), cap);
    aliasLists.computeIfAbsent(cap.player, k -> new ArrayList<>()).add(0, cap);
    // C prints a given but empty title's NULL with glibc's "(null)"
    String shownTitle = cap.title == null ? "(null)" : cap.title;
    if (!hasJoined) {
      chp.who.add(0, new Channel.Member(player.getDbRef(), true));
      updateConnected(ctx.database(), chp);
      if (announced(player)) {
        message(
            ctx,
            chp,
            "[" + chp.name + "] " + player.getName() + " has joined this channel.",
            player);
      }
      if (title != null) {
        Notify.notify(
            ctx,
            player,
            Lbuf.cap(
                "Channel '"
                    + chp.name
                    + "' added with alias '"
                    + alias
                    + "' and title '"
                    + shownTitle
                    + "'."));
      } else {
        Notify.notify(ctx, player, "Channel '" + chp.name + "' added with alias '" + alias + "'.");
      }
    } else if (title != null) {
      Notify.notify(
          ctx,
          player,
          Lbuf.cap(
              "Alias '"
                  + alias
                  + "' with title '"
                  + shownTitle
                  + "' added for channel '"
                  + chp.name
                  + "'."));
    } else {
      Notify.notify(ctx, player, "Alias '" + alias + "' added for channel '" + chp.name + "'.");
    }
  }

  /** {@code channel_clr}: every alias, then off every channel those named (with "has left"). */
  void clear(ExecutionContext ctx, MushObject player) {
    List<ChannelAlias> list = aliasLists.get(player.getDbRef());
    if (list == null) {
      return;
    }
    List<Channel> on = new ArrayList<>();
    for (ChannelAlias cap : new ArrayList<>(list)) {
      if (!on.contains(cap.channel)) {
        on.add(cap.channel);
      }
      aliases.remove(ChannelAlias.key(cap.player, cap.alias));
    }
    aliasLists.remove(player.getDbRef());
    for (Channel chp : on) {
      removeFromChannel(ctx, player, chp, false);
    }
  }

  /** {@code comsys_chown}: {@code from}'s channels now belong to {@code to}. */
  void chown(DbRef from, DbRef to) {
    for (Channel chp : channels.values()) {
      if (chp.owner.equals(from)) {
        chp.owner = to;
      }
    }
  }

  /** {@code process_comsys}: {@code on}, {@code off}, {@code who}, or a message. */
  void process(ExecutionContext ctx, MushObject player, String arg, ChannelAlias cap) {
    Database db = ctx.database();
    Channel chp = cap.channel;
    if (arg.isEmpty()) {
      Notify.notify(ctx, player, "No message.");
      return;
    }
    switch (arg) {
      case "on", "off" -> {
        Channel.Member wp = chp.member(player.getDbRef());
        if (wp == null) {
          Notify.notify(ctx, player, "An unusual channel error has been detected.");
          return;
        }
        boolean on = arg.equals("on");
        if (wp.listening == on) {
          Notify.notify(
              ctx,
              player,
              (on ? "You are already on channel " : "You are not on channel ") + chp.name + ".");
          return;
        }
        wp.listening = on;
        if (!on) {
          Notify.notify(ctx, player, "You leave channel " + chp.name + ".");
        }
        if (announced(player)) {
          message(
              ctx,
              chp,
              "["
                  + chp.name
                  + "] "
                  + player.getName()
                  + (on ? " has joined this channel." : " has left this channel."),
              player);
        }
      }
      case "who" -> {
        Notify.notify(ctx, player, "-- Players --");
        for (Channel.Member wp : chp.connected) {
          MushObject x = db.get(wp.player);
          if (isPlayer(x)
              && wp.listening
              && connected(x)
              && (!hidden(x) || AttributeAccess.seeHidden(db, player))) {
            Notify.notify(ctx, player, Looking.unparseObject(ctx, player, wp.player, false));
          }
        }
        Notify.notify(ctx, player, "-- Objects -- ");
        for (Channel.Member wp : chp.connected) {
          MushObject x = db.get(wp.player);
          if (!isPlayer(x) && wp.listening) {
            Notify.notify(ctx, player, Looking.unparseObject(ctx, player, wp.player, false));
          }
        }
        Notify.notify(ctx, player, "-- " + chp.name + " --");
      }
      default -> transmit(ctx, player, arg, cap);
    }
  }

  private void transmit(ExecutionContext ctx, MushObject player, String arg, ChannelAlias cap) {
    Database db = ctx.database();
    Channel chp = cap.channel;
    if (player.hasFlag(Flag.GAGGED)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (!isListening(player.getDbRef(), chp)) {
      Notify.notify(ctx, player, "You must be on " + chp.name + " to do that.");
      return;
    }
    if (!okTransmit(ctx, player, chp)) {
      Notify.notify(ctx, player, "You cannot transmit on that channel.");
      return;
    }
    if (!Money.payFor(db, player, player.hasPower(Power.GUEST) ? 0 : chp.charge)) {
      Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
      return;
    }
    chp.chargeCollected += chp.charge;
    MushObject owner = db.get(chp.owner);
    if (owner != null) {
      Money.giveTo(db, owner, chp.charge);
    }
    String name =
        cap.title == null ? player.getName() : Lbuf.cap(cap.title + " " + player.getName());
    String msg;
    if (arg.charAt(0) == ':') {
      msg = "[" + chp.name + "] " + name + " " + arg.substring(1);
    } else if (arg.charAt(0) == ';') {
      msg = "[" + chp.name + "] " + name + arg.substring(1);
    } else {
      msg = "[" + chp.name + "] " + name + " says, \"" + arg + "\"";
    }
    message(ctx, chp, Lbuf.cap(msg), player);
  }

  /**
   * {@code do_comsys}: a line whose first word is one of {@code player}'s aliases goes to that
   * channel; false when it isn't one.
   */
  boolean handleLine(ExecutionContext ctx, MushObject player, String line) {
    if (line.isEmpty()) {
      return false;
    }
    int end = CLocale.skipNonSpace(line, 0);
    ChannelAlias cap = alias(player.getDbRef(), line.substring(0, end));
    if (cap == null) {
      return false;
    }
    String arg = line.substring(CLocale.skipSpace(line, end));
    if (arg.isEmpty()) {
      Notify.notify(ctx, player, "No message.");
      return true;
    }
    process(ctx, player, arg, cap);
    return true;
  }

  /** {@code comsys_connect}. */
  void connected(ExecutionContext ctx, MushObject player) {
    for (Channel chp : channelsInOrder()) {
      if (chp.member(player.getDbRef()) != null) {
        updateConnected(ctx.database(), chp);
        if ((chp.flags & Channel.LOUD) != 0
            && !hidden(player)
            && isListening(player.getDbRef(), chp)) {
          message(ctx, chp, "[" + chp.name + "] " + player.getName() + " has connected.", player);
        }
      }
    }
  }

  /** {@code comsys_disconnect}. */
  void disconnected(ExecutionContext ctx, MushObject player) {
    for (Channel chp : channelsInOrder()) {
      if (chp.member(player.getDbRef()) != null) {
        if ((chp.flags & Channel.LOUD) != 0
            && !hidden(player)
            && isListening(player.getDbRef(), chp)) {
          message(
              ctx, chp, "[" + chp.name + "] " + player.getName() + " has disconnected.", player);
        }
        updateConnected(ctx.database(), chp);
      }
    }
  }

  /**
   * {@code create_player}'s join: guests to the guests channel, others to the public one -- and,
   * with {@code NEWBIE_CHANNEL}, then to the newbie channel (production-verified for a player
   * created at login; guess: not robots, nor guests).
   */
  void playerCreated(ExecutionContext ctx, MushObject player, boolean guest) {
    if (AttributeAccess.isGod(player)) {
      return;
    }
    if (guest) {
      if (!guestsChannel.isEmpty()) {
        join(ctx, player, guestsChannel, guestsAlias, null);
      }
    } else {
      if (!publicChannel.isEmpty()) {
        join(ctx, player, publicChannel, publicAlias, null);
      }
      if (!newbieChannel.isEmpty() && !player.hasFlag(Flag.ROBOT)) {
        join(ctx, player, newbieChannel, newbieAlias, null);
      }
    }
  }
}
