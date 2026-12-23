package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.Guests;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.SiteRule;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.Connections.TextFile;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.LoginData;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import java.util.List;
import java.util.Locale;
import org.slf4j.event.Level;

/**
 * The {@link GameServer}'s logins: {@code netcommon.c}'s {@code check_connect} (connecting,
 * creating, guests, refusals), {@code announce_connect}/{@code announce_disconnect} with their
 * broadcasts and {@code @aconnect}/{@code @adisconnect} actions, and {@code record_login}.
 */
final class Logins {

  private final GameServer server;
  private final CommandProcessor processor;
  private final Database db;
  private final MushConfig config;
  private final TextFiles files;

  Logins(GameServer server, CommandProcessor processor, TextFiles files) {
    this.server = server;
    this.processor = processor;
    this.db = processor.database();
    this.config = db.config();
    this.files = files;
  }

  /** {@code check_connect}: a line from a connection not logged in. */
  void checkConnect(Descriptor d, String msg) {
    d.inputTotal -= msg.length() + 1;
    ConnectLine line = parseConnect(msg);
    String command = line.command();
    // max_players: negative means no limit; C's two tests differ -- connecting is refused at the
    // maximum (nplayers < max), creating only past it (nplayers > max)
    int max = config.maxPlayers();
    if (command.startsWith("co") || command.startsWith("cd")) {
      String user = line.user();
      String password = line.password();
      if (Guests.wanted(db, user) && db.isEnabled(ControlFlag.LOGINS)) {
        String guest = Guests.make(processor, d::queueRaw);
        if (guest == null) {
          d.queueRaw("All guests are tied up, please try again later.\n");
          return;
        }
        user = guest;
        password = config.guestPrefix();
      }
      boolean full = max >= 0 && server.connectedCount() >= max;
      MushObject player = connectPlayer(d, user, password);
      if (player == null) {
        GameLog.at(config, LogCategory.SECURITY, Level.WARN)
            .addKeyValue("name", user)
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("failed login");
        d.queueRaw(GameServer.CONNECT_FAIL);
        if (--d.retriesLeft <= 0) {
          server.shutdownSocket(d, GameServer.Reason.BADLOGIN);
        }
      } else if ((db.isEnabled(ControlFlag.LOGINS) && !full)
          || AttributeAccess.isWizard(db, player)
          || AttributeAccess.isRoyalty(player)
          || AttributeAccess.isGod(player)) {
        if (command.startsWith("cd") && AttributeAccess.isWizard(db, player)) {
          player.addFlag(Flag.DARK);
        }
        if (player.hasPower(Power.GUEST) && (d.hostInfo & SiteRule.NO_GUEST) != 0) {
          failConnection(d, TextFile.BADSITE, config.downMotdMessage(), GameServer.Reason.GAMEDOWN);
          return;
        }
        if (player.hasPower(Power.GUEST)) {
          logIn(d, player, TextFile.GUEST);
          return;
        }
        AttributeValue last = player.getAttribute(BuiltinAttributes.LAST);
        boolean newUser = last == null || last.text().isEmpty();
        TextFile motd = newUser ? TextFile.NEWUSER : TextFile.MOTD;
        if (AttributeAccess.isWizard(db, player)) {
          logIn(d, player, motd, TextFile.WIZMOTD);
        } else {
          logIn(d, player, motd);
        }
      } else if (!db.isEnabled(ControlFlag.LOGINS)) {
        failConnection(d, TextFile.DOWN, config.downMotdMessage(), GameServer.Reason.GAMEDOWN);
      } else {
        failConnection(d, TextFile.FULL, config.fullMotdMessage(), GameServer.Reason.GAMEFULL);
      }
    } else if (command.startsWith("cr")) {
      if (!db.isEnabled(ControlFlag.LOGINS)) {
        failConnection(d, TextFile.DOWN, config.downMotdMessage(), GameServer.Reason.GAMEDOWN);
        return;
      }
      if (max >= 0 && server.connectedCount() > max) {
        failConnection(d, TextFile.FULL, config.fullMotdMessage(), GameServer.Reason.GAMEFULL);
        return;
      }
      if ((d.hostInfo & SiteRule.REGISTRATION) != 0) {
        d.queueWrite(files.get(TextFile.CREATE_REGISTER));
        return;
      }
      MushObject player = Players.create(db, line.user(), line.password(), false, message -> {});
      if (player == null) {
        GameLog.at(config, LogCategory.CREATE)
            .addKeyValue("name", line.user())
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("player creation refused");
        d.queueRaw(GameServer.CREATE_FAIL);
      } else {
        GameLog.at(config, LogCategory.CREATE)
            .addKeyValue("player", GameLog.object(player))
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("player created at login");
        processor.modules().playerCreated(processor.context(player), player, false);
        Locations.move(db, player, Players.startRoom(db));
        logIn(d, player, TextFile.NEWUSER);
      }
    } else {
      server.welcome(d);
    }
  }

  /**
   * {@code failconn}: a refused login or creation sees the file ({@code down_file} or {@code
   * full_file}) and the one-line message, and is disconnected.
   */
  private void failConnection(
      Descriptor d, TextFile file, String message, GameServer.Reason reason) {
    GameLog.at(config, LogCategory.LOGINS)
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", d.address)
        .addKeyValue("reason", reason.name().toLowerCase(Locale.ROOT))
        .log("login refused");
    d.queueWrite(files.get(file));
    if (!message.isEmpty()) {
      d.queueRaw(message);
      d.queueRaw("\r\n");
    }
    server.shutdownSocket(d, reason);
  }

  /** {@code player} logs in on {@code d}: the given screens, then {@code announce_connect}. */
  private void logIn(Descriptor d, MushObject player, TextFile... screens) {
    // a player in an @program is in it on the new connection too
    d.program = server.program(player);
    d.logIn(player, server.now());
    GameLog.at(config, LogCategory.LOGINS)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", d.address)
        .log("connected");
    for (TextFile screen : screens) {
      d.queueWrite(files.get(screen));
    }
    announceConnect(player, d);
    if (d.program != null) {
      d.queueRaw(GameServer.PROGRAM_PROMPT);
    }
  }

  /** {@code parse_connect}'s three words; all empty for a line that isn't one. */
  record ConnectLine(String command, String user, String password) {
    static final ConnectLine EMPTY = new ConnectLine("", "", "");
  }

  /** {@code parse_connect}: command, user (in quotes with player_name_spaces), password. */
  ConnectLine parseConnect(String msg) {
    if (msg.length() > CBuffers.MBUF_SIZE) {
      return ConnectLine.EMPTY;
    }
    int n = msg.length();
    int start = CLocale.skipSpace(msg, 0);
    int p = CLocale.skipNonSpace(msg, start);
    String command = msg.substring(start, p);
    p = CLocale.skipSpace(msg, p);
    String user;
    if (config.playerNameSpaces() && p < n && msg.charAt(p) == '"') {
      StringBuilder quoted = new StringBuilder();
      while (p < n && (msg.charAt(p) == '"' || CLocale.isSpace(msg.charAt(p)))) {
        p++;
      }
      while (p < n && msg.charAt(p) != '"') {
        while (p < n && !CLocale.isSpace(msg.charAt(p)) && msg.charAt(p) != '"') {
          quoted.append(msg.charAt(p++));
        }
        if (p < n && msg.charAt(p) == '"') {
          break;
        }
        p = CLocale.skipSpace(msg, p);
        if (p < n && msg.charAt(p) != '"') {
          quoted.append(' ');
        }
      }
      while (p < n && msg.charAt(p) == '"') {
        p++;
      }
      user = quoted.toString();
    } else {
      start = p;
      p = CLocale.skipNonSpace(msg, p);
      user = msg.substring(start, p);
    }
    start = CLocale.skipSpace(msg, p);
    p = CLocale.skipNonSpace(msg, start);
    return new ConnectLine(command, user, msg.substring(start, p));
  }

  /**
   * {@code connect_player}: the player, if the password fits (a wrong one is recorded in its login
   * record). On the first login of a day it gets its pay; its {@code Last} becomes now.
   */
  private MushObject connectPlayer(Descriptor d, String name, String password) {
    MushObject player = ObjectMatching.lookupPlayer(db, null, name, false);
    if (player == null) {
      return null;
    }
    if (!Players.checkPassword(player, password)) {
      LoginData record = loginData(player);
      record.recordBad(d.address, CTime.ctime(db.clock().instant(), db.clock().getZone()));
      player.setAttribute(BuiltinAttributes.LOGINDATA, record.encode());
      return null;
    }
    String now = CTime.ctime(db.clock().instant(), db.clock().getZone());
    payDaily(player, now);
    player.setAttribute(BuiltinAttributes.LAST, now);
    return player;
  }

  /** How much of a {@code ctime} text C compares to tell days apart: {@code Wed Dec 23}. */
  private static final int DAY_LENGTH = 10;

  /**
   * {@code connect_player}'s salary: unless {@code player}'s last login was on the same weekday and
   * date (C ignores the year) or it has {@code earn_limit} already, it gets its {@code Allowance},
   * which may be inherited, or else the {@code paycheck}.
   */
  private void payDaily(MushObject player, String now) {
    AttributeValue last = player.getAttribute(BuiltinAttributes.LAST);
    if (last != null && last.text().regionMatches(0, now, 0, DAY_LENGTH)) {
      return;
    }
    if (player.getPennies() >= config.earnLimit()) {
      return;
    }
    String allowance = AttributeAccess.inheritedText(db, player, BuiltinAttributes.ALLOWANCE);
    Money.giveTo(db, player, allowance.isEmpty() ? config.paycheck() : CNumbers.atoi(allowance));
  }

  /** {@code announce_connect}. */
  private void announceConnect(MushObject player, Descriptor d) {
    d.timeout = server.timeoutFor(player);
    server.recordPlayers = Math.max(server.recordPlayers, server.connectedCount());
    player.addFlag(Flag.CONNECTED);
    if (d.puebloClient) {
      player.addFlag(Flag.HTML);
    }
    boolean ansi = config.ansiColors();
    if (!config.motdMessage().isEmpty()) {
      server.rawNotify(
          player,
          ansi
              ? "\n" + Ansi.HILITE + "MOTD:" + Ansi.NORMAL + " " + config.motdMessage() + "\n"
              : "\nMOTD: " + config.motdMessage() + "\n");
    }
    if (AttributeAccess.isWizard(db, player)) {
      if (!config.wizardMotdMessage().isEmpty()) {
        server.rawNotify(
            player,
            ansi
                ? Ansi.HILITE + "WIZMOTD:" + Ansi.NORMAL + " " + config.wizardMotdMessage() + "\n"
                : "WIZMOTD: " + config.wizardMotdMessage() + "\n");
      }
      if (!db.isEnabled(ControlFlag.LOGINS)) {
        server.rawNotify(player, "*** Logins are disabled.");
      }
    }
    AttributeValue pageLock = player.getAttribute(BuiltinAttributes.LPAGE);
    if (pageLock != null && !pageLock.text().isEmpty()) {
      server.rawNotify(player, "Your PAGE LOCK is set.  You may be unable to receive some pages.");
    }
    player.removeFlag(Flag.VACATION);
    String message;
    if (server.connectionsOf(player) < 2) {
      message = player.getName() + " has connected.";
      broadcast(
          Flag.WATCHER,
          "GAME: "
              + player.getName()
              + (player.hasFlag(Flag.DARK) ? " has DARK-connected." : " has connected."));
    } else {
      message = player.getName() + " has reconnected.";
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has reconnected.");
    }
    announce(player, message);
    processor.modules().connected(processor.context(player), player);
    if (player.hasFlag(Flag.SUSPECT)) {
      broadcast(Flag.WIZARD, "[Suspect] " + player.getName() + " has connected.");
    }
    if ((d.hostInfo & SiteRule.SUSPECT) != 0) {
      broadcast(
          Flag.WIZARD, "[Suspect site: " + d.address + "] " + player.getName() + " has connected.");
    }
    connectActions(player, BuiltinAttributes.ACONNECT, List.of());
    recordLogin(player, d);
    Looking.lookIn(
        processor.context(player),
        player,
        player.getLocation(),
        Looking.SHOW_EXITS | Looking.OBEY_TERSE | Looking.SHOW_VRML);
  }

  private static LoginData loginData(MushObject player) {
    AttributeValue value = player.getAttribute(BuiltinAttributes.LOGINDATA);
    return LoginData.decode(value == null ? "" : value.text());
  }

  /**
   * {@code record_login}'s success: the player hears of failed attempts since its last login and
   * where that came from, and {@code Logindata} and {@code Lastsite} are updated.
   */
  private void recordLogin(MushObject player, Descriptor d) {
    ExecutionContext ctx = processor.context(player);
    LoginData record = loginData(player);
    if (record.newBad() > 0) {
      int n = record.newBad();
      Notify.notify(
          ctx,
          player,
          "**** "
              + n
              + " failed connect"
              + (n == 1 ? "" : "s")
              + " since your last successful connect. ****");
      LoginData.Entry last = record.bad(0);
      Notify.notify(
          ctx, player, "Most recent attempt was from " + last.host() + " on " + last.time() + ".");
    }
    if (record.good(0).isSet()) {
      LoginData.Entry last = record.good(0);
      Notify.notify(
          ctx, player, "Last connect was from " + last.host() + " on " + last.time() + ".");
    }
    processor.modules().loggedIn(ctx, player);
    record.recordGood(d.address, CTime.ctime(db.clock().instant(), db.clock().getZone()));
    player.setAttribute(BuiltinAttributes.LASTSITE, d.address);
    player.setAttribute(BuiltinAttributes.LOGINDATA, record.encode());
  }

  /**
   * Queues {@code attribute} ({@code @aconnect} or {@code @adisconnect}) caused by {@code player}:
   * the player's own, the master room's and its contents' ({@code use_global_aconn}; with {@code
   * global_aconn_uselocks} only those whose USE lock it passes), and its location's zone's -- a
   * zone thing's own, a zone room's contents'. No registers, as C passes none.
   */
  private void connectActions(MushObject player, AttributeDefinition attribute, List<String> args) {
    ExecutionContext ctx = processor.context(player);
    queueAction(ctx, player, player, attribute, args);
    MushObject master = db.get(config.masterRoom());
    if (MushObject.isGood(master) && config.useGlobalAconn()) {
      queueAction(ctx, master, player, attribute, args);
      for (MushObject obj : Locations.contents(db, master)) {
        if (!config.globalAconnUselocks()
            || Locks.couldDoit(ctx, player, obj, BuiltinAttributes.LUSE)) {
          queueAction(ctx, obj, player, attribute, args);
        }
      }
    }
    MushObject loc = db.get(player.getLocation());
    MushObject zone = loc == null ? null : db.get(loc.getZone());
    if (config.haveZones() && MushObject.isGood(zone)) {
      if (zone.getType() == ObjectType.THING) {
        queueAction(ctx, zone, player, attribute, args);
      } else if (zone.getType() == ObjectType.ROOM) {
        for (MushObject obj : Locations.contents(db, zone)) {
          queueAction(ctx, obj, player, attribute, args);
        }
      }
    }
  }

  private void queueAction(
      ExecutionContext ctx,
      MushObject obj,
      MushObject player,
      AttributeDefinition attribute,
      List<String> args) {
    String action = AttributeAccess.getInherited(db, obj, attribute).text();
    if (!action.isEmpty()) {
      Queue.add(ctx, obj, player, action, args, CommandQueue.emptyRegisters());
    }
  }

  /** {@code announce_disconnect}. */
  void announceDisconnect(Descriptor d, String reason) {
    MushObject player = d.player;
    if (player.hasFlag(Flag.SUSPECT)) {
      broadcast(Flag.WIZARD, "[Suspect] " + player.getName() + " has disconnected.");
    }
    if ((d.hostInfo & SiteRule.SUSPECT) != 0) {
      broadcast(
          Flag.WIZARD,
          "[Suspect site: " + d.address + "] " + player.getName() + " has disconnected.");
    }
    if (server.connectionsOf(player) < 2) {
      announce(player, player.getName() + " has disconnected.");
      processor.modules().disconnecting(processor.context(player), player);
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has disconnected.");
      player.removeFlag(Flag.CONNECTED);
      player.removeFlag(Flag.HTML);
      processor.modules().disconnected(processor.context(player), player);
      connectActions(player, BuiltinAttributes.ADISCONNECT, List.of(reason));
      GameServer.undoAutoDark(d);
      if (player.hasPower(Power.GUEST)) {
        player.addFlag(Flag.DARK);
      }
    } else {
      announce(player, player.getName() + " has partially disconnected.");
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has partially disconnected.");
    }
  }

  /** The connect/disconnect {@code notify_check}: the player's surroundings, as the enactor. */
  private void announce(MushObject player, String message) {
    int key = Notify.INV;
    boolean hidden = player.hasFlag(Flag.DARK) && AttributeAccess.canHide(db, player);
    if (!player.getLocation().equals(DbRef.NOTHING) && !hidden) {
      key |= Notify.NBR | Notify.NBR_EXITS | Notify.LOC | Notify.FWDLIST;
    }
    ExecutionContext ctx = processor.context(player);
    Notify.notifyCheck(ctx, player, player, message, key);
  }

  /** {@code raw_broadcast}: to every logged-in connection whose player has {@code flag}. */
  private void broadcast(Flag flag, String message) {
    for (Descriptor d : List.copyOf(server.descriptors())) {
      if (d.isConnected() && d.player.hasFlag(flag)) {
        server.queueLine(d, message);
        d.flush();
      }
    }
  }
}
