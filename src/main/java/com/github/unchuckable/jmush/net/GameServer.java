package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The game's network loop: {@code bsd.c}'s {@code shovechars} with {@code netcommon.c}'s command
 * and login handling, on one thread -- the game thread. A {@link Selector} plays {@code select()}:
 * each pass refills command quotas, runs queued input lines round-robin (one per connection per
 * round, while quota lasts: {@code process_commands}), then waits for sockets and reads or writes
 * them. Nothing here is touched from another thread except {@link #shutdown}.
 *
 * <p>Output goes where C's {@code raw_notify} sends it: the server is the command processor's
 * {@link com.github.unchuckable.jmush.mushcode.CommandState.Sink sink} and the database's {@link
 * Connections}, so a message to a connected player is queued on each of its connections as it's
 * made.
 *
 * <p>Not yet: the command queue and timers ({@code @wait}, idle timeouts, {@code dispatch()}),
 * {@code @aconnect}/{@code @adisconnect}, the {@code look} after connecting, guests, site lists,
 * hostname lookups, {@code INFO}, {@code @doing}, money, the relay, Pueblo's {@code look} markup.
 */
public final class GameServer implements Connections {

  /** Why a connection ends: C's {@code R_*}, with the reason {@code @adisconnect} would get. */
  enum Reason {
    QUIT("quit"),
    TIMEOUT("timeout"),
    BOOT("boot"),
    SOCKDIED("netdeath"),
    GOING_DOWN("shutdown"),
    BADLOGIN("badlogin"),
    GAMEDOWN("nologins"),
    LOGOUT("logout"),
    GAMEFULL("full");

    final String message;

    Reason(String message) {
      this.message = message;
    }
  }

  static final String CONNECT_FAIL =
      "Either that player does not exist, or has a different password.\r\n";
  static final String CREATE_FAIL =
      "Either there is already a player with that name, or that name is illegal.\r\n";

  /** {@code PUEBLO_SUPPORT_MSG}: what a Pueblo client looks for (oracle-verified). */
  static final String PUEBLO_SUPPORT_MSG = "This world is Pueblo 1.0 enhanced\r\n\r\n";

  /** C's {@code ANSI_HILITE}. */
  private static final String HILITE = "\033[1m";

  /** {@code logout_cmdtable}: what a connection that isn't logged in may type (exact case). */
  private static final Map<String, LoggedOutCommand> LOGGED_OUT =
      Map.of(
          "DOING", LoggedOutCommand.DOING,
          "LOGOUT", LoggedOutCommand.LOGOUT,
          "OUTPUTPREFIX", LoggedOutCommand.OUTPUTPREFIX,
          "OUTPUTSUFFIX", LoggedOutCommand.OUTPUTSUFFIX,
          "PUEBLOCLIENT", LoggedOutCommand.PUEBLOCLIENT,
          "QUIT", LoggedOutCommand.QUIT,
          "SESSION", LoggedOutCommand.SESSION,
          "WHO", LoggedOutCommand.WHO);

  /** {@code MBUF_SIZE}: a longer connect line is no connect at all. */
  private static final int MBUF_SIZE = 400;

  private final Database db;
  private final MushConfig config;
  private final CommandProcessor processor;
  private final TextFiles files;
  private final WhoList who;

  /** {@code descriptor_list}: newest first, as C links new descriptors in front. */
  private final List<Descriptor> descriptors = new ArrayList<>();

  private final ByteBuffer readBuffer = ByteBuffer.allocate(8000);
  private Selector selector;
  private ServerSocketChannel listener;
  private SelectionKey listenerKey;
  private volatile boolean shutdown;
  private int nextNumber = 1;

  /** {@code mudstate.record_players}. */
  int recordPlayers;

  public GameServer(CommandProcessor processor, TextFiles files) {
    this.processor = processor;
    this.db = processor.database();
    this.config = db.config();
    this.files = files;
    this.who = new WhoList(this);
    db.setConnections(this);
    processor.setSink(
        new CommandState.Sink() {
          @Override
          public void notify(DbRef target, String message) {
            rawNotify(target, message);
          }

          @Override
          public void notifyHtml(DbRef target, String message) {
            rawNotifyHtml(target, message);
          }
        });
  }

  /** Opens the listening socket ({@code make_socket}); returns the port it got. */
  public int bind(SocketAddress address) throws IOException {
    selector = Selector.open();
    listener = ServerSocketChannel.open();
    listener.bind(address);
    listener.configureBlocking(false);
    listenerKey = listener.register(selector, SelectionKey.OP_ACCEPT);
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  /** Stops {@link #run} soon; callable from any thread. */
  public void shutdown() {
    shutdown = true;
    Selector s = selector;
    if (s != null) {
      s.wakeup();
    }
  }

  /** {@code shovechars}: runs until {@link #shutdown}. Call {@link #bind} first. */
  public void run() throws IOException {
    long lastSlice = System.nanoTime();
    try {
      while (!shutdown) {
        lastSlice = updateQuotas(lastSlice, System.nanoTime());
        processCommands();
        if (shutdown) {
          break;
        }
        boolean pendingInput = false;
        for (Descriptor d : descriptors) {
          SelectionKey key = d.channel.keyFor(selector);
          int ops = (d.input.isEmpty() ? SelectionKey.OP_READ : 0);
          if (d.hasOutput()) {
            ops |= SelectionKey.OP_WRITE;
          }
          key.interestOps(ops);
          pendingInput |= !d.input.isEmpty();
        }
        // C waits for que_next() (the command queue, not ported yet); jmush wakes for the next
        // timeslice when throttled input is waiting
        long timeout =
            pendingInput
                ? Math.max(
                    1,
                    (lastSlice + config.timeslice() * 1_000_000L - System.nanoTime()) / 1_000_000L)
                : 1000;
        selector.select(timeout);
        Set<SelectionKey> ready = new HashSet<>(selector.selectedKeys());
        selector.selectedKeys().clear();
        if (ready.contains(listenerKey) && listenerKey.isAcceptable()) {
          accept();
        }
        for (Descriptor d : List.copyOf(descriptors)) {
          SelectionKey key = d.channel.keyFor(selector);
          if (key == null || !ready.contains(key) || d.closed) {
            continue;
          }
          if (key.isReadable() && !read(d)) {
            shutdownSocket(d, Reason.SOCKDIED);
            continue;
          }
          if (key.isValid() && key.isWritable() && !d.flush()) {
            shutdownSocket(d, Reason.SOCKDIED);
          }
        }
      }
    } finally {
      for (Descriptor d : List.copyOf(descriptors)) {
        shutdownSocket(d, Reason.GOING_DOWN);
      }
      listener.close();
      selector.close();
    }
  }

  /** {@code update_quotas}: whole timeslices since {@code last} refill every connection. */
  private long updateQuotas(long last, long current) {
    long slice = config.timeslice() * 1_000_000L;
    long slices = slice <= 0 ? 0 : (current - last) / slice;
    if (slices > 0) {
      for (Descriptor d : descriptors) {
        long quota = d.quota + config.commandQuotaIncrement() * slices;
        d.quota = (int) Math.min(quota, config.commandQuotaMax());
      }
    }
    return last + slices * slice;
  }

  /** {@code process_commands}: one line per connection per round, while there are any. */
  private void processCommands() {
    int processed;
    do {
      processed = 0;
      for (Descriptor d : List.copyOf(descriptors)) {
        if (d.closed || d.quota <= 0 || d.input.isEmpty()) {
          continue;
        }
        d.quota--;
        processed++;
        String line = d.nextLine();
        d.lastTime = now();
        doCommand(d, line);
      }
    } while (processed > 0);
  }

  private void accept() throws IOException {
    SocketChannel channel = listener.accept();
    if (channel == null) {
      return;
    }
    channel.configureBlocking(false);
    String address =
        channel.getRemoteAddress() instanceof InetSocketAddress inet
            ? inet.getAddress().getHostAddress()
            : String.valueOf(channel.getRemoteAddress());
    Descriptor d = new Descriptor(channel, address, nextNumber++, config.outputLimit());
    // initializesock
    d.connectedAt = now();
    d.retriesLeft = config.retryLimit();
    d.quota = config.commandQuotaMax();
    channel.register(selector, SelectionKey.OP_READ, d);
    descriptors.add(0, d);
    welcome(d);
  }

  private boolean read(Descriptor d) {
    try {
      readBuffer.clear();
      int got = d.channel.read(readBuffer);
      if (got <= 0) {
        return got == 0;
      }
      d.receive(readBuffer.array(), got);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /** {@code mudstate.now}: seconds since the epoch, from the database's clock. */
  long now() {
    return db.clock().instant().getEpochSecond();
  }

  List<Descriptor> descriptors() {
    return descriptors;
  }

  Database database() {
    return db;
  }

  // --- commands --------------------------------------------------------------------------------

  /** {@code do_command}: a line from {@code d}. */
  void doCommand(Descriptor d, String command) {
    int space = 0;
    while (space < command.length() && !CLocale.isSpace(command.charAt(space))) {
      space++;
    }
    String name = command.substring(0, space);
    String arg = space < command.length() ? command.substring(space + 1) : "";
    LoggedOutCommand loggedOut = d.connected ? null : LOGGED_OUT.get(name);
    if (loggedOut == null) {
      if (d.connected) {
        d.commandCount++;
        if (d.outputPrefix != null) {
          queueString(d, d.outputPrefix);
          d.queueRaw("\r\n");
        }
        processor.typed(d.player, command);
        if (!d.closed && d.outputSuffix != null) {
          queueString(d, d.outputSuffix);
          d.queueRaw("\r\n");
        }
      } else {
        checkConnect(d, command);
      }
      return;
    }
    d.commandCount++;
    boolean fix =
        loggedOut != LoggedOutCommand.OUTPUTPREFIX && loggedOut != LoggedOutCommand.OUTPUTSUFFIX;
    if (fix && d.outputPrefix != null) {
      queueString(d, d.outputPrefix);
      d.queueRaw("\r\n");
    }
    perform(d, loggedOut, arg);
    if (fix && !d.closed && d.outputSuffix != null) {
      queueString(d, d.outputSuffix);
      d.queueRaw("\r\n");
    }
  }

  /** {@code logged_out}: the player's first connection that isn't idle does {@code command}. */
  @Override
  public void loggedOut(MushObject player, LoggedOutCommand command, String argument) {
    long now = now();
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.connected && d.player == player && now - d.lastTime == 0) {
        perform(d, command, argument);
        return;
      }
    }
  }

  private void perform(Descriptor d, LoggedOutCommand command, String argument) {
    switch (command) {
      case QUIT -> shutdownSocket(d, Reason.QUIT);
      case LOGOUT -> shutdownSocket(d, Reason.LOGOUT);
      case WHO, DOING, SESSION -> who.dump(d, argument, command);
      case OUTPUTPREFIX -> d.outputPrefix = userString(argument);
      case OUTPUTSUFFIX -> d.outputSuffix = userString(argument);
      case PUEBLOCLIENT -> {
        d.puebloClient = true;
        if (d.player != null) {
          d.player.addFlag(Flag.HTML);
        }
        queueString(d, config.puebloMessage());
        d.queueRaw("\r\n");
        d.queueWrite(files.get(TextFiles.Kind.HTMLCONN));
      }
    }
  }

  /** {@code set_userstring}: leading whitespace cut; nothing left clears it. */
  private static String userString(String text) {
    int i = 0;
    while (i < text.length() && CLocale.isSpace(text.charAt(i))) {
      i++;
    }
    return i == text.length() ? null : text.substring(i);
  }

  // --- logging in ------------------------------------------------------------------------------

  /**
   * {@code welcome_user}: Pueblo's greeting (3.0 builds with PUEBLO_SUPPORT), the connect screen.
   */
  private void welcome(Descriptor d) {
    d.queueRaw(PUEBLO_SUPPORT_MSG);
    d.queueWrite(files.get(TextFiles.Kind.CONNECT));
  }

  /** {@code check_connect}: a line from a connection not logged in. */
  private void checkConnect(Descriptor d, String msg) {
    d.inputTotal -= msg.length() + 1;
    String[] parsed = parseConnect(msg);
    String command = parsed[0];
    String user = parsed[1];
    String password = parsed[2];
    if (command.startsWith("co") || command.startsWith("cd")) {
      int max = config.maxPlayers();
      int nplayers = max < 0 ? max - 1 : connectedCount();
      MushObject player = connectPlayer(user, password);
      if (player == null) {
        d.queueRaw(CONNECT_FAIL);
        if (--d.retriesLeft <= 0) {
          shutdownSocket(d, Reason.BADLOGIN);
        }
      } else if (nplayers < max
          || AttributeAccess.isWizard(db, player)
          || AttributeAccess.isRoyalty(player)
          || AttributeAccess.isGod(player)) {
        if (command.startsWith("cd") && AttributeAccess.isWizard(db, player)) {
          player.addFlag(Flag.DARK);
        }
        d.connected = true;
        d.connectedAt = now();
        d.player = player;
        AttributeValue last = player.getAttribute(BuiltinAttributes.LAST);
        boolean newUser = last == null || last.text().isEmpty();
        d.queueWrite(files.get(newUser ? TextFiles.Kind.NEWUSER : TextFiles.Kind.MOTD));
        if (AttributeAccess.isWizard(db, player)) {
          d.queueWrite(files.get(TextFiles.Kind.WIZMOTD));
        }
        announceConnect(player, d);
      } else {
        shutdownSocket(d, Reason.GAMEFULL);
      }
    } else if (command.startsWith("cr")) {
      int max = config.maxPlayers();
      int nplayers = max < 0 ? max : connectedCount();
      if (nplayers > max) {
        shutdownSocket(d, Reason.GAMEFULL);
        return;
      }
      MushObject player = Players.create(db, user, password, false, message -> {});
      if (player == null) {
        d.queueRaw(CREATE_FAIL);
      } else {
        Locations.move(db, player, Players.startRoom(db));
        d.connected = true;
        d.connectedAt = now();
        d.player = player;
        d.queueWrite(files.get(TextFiles.Kind.NEWUSER));
        announceConnect(player, d);
      }
    } else {
      welcome(d);
    }
  }

  /** {@code parse_connect}: command, user (in quotes with player_name_spaces), password. */
  String[] parseConnect(String msg) {
    if (msg.length() > MBUF_SIZE) {
      return new String[] {"", "", ""};
    }
    int p = 0;
    int n = msg.length();
    p = skipSpace(msg, p);
    int start = p;
    while (p < n && !CLocale.isSpace(msg.charAt(p))) {
      p++;
    }
    String command = msg.substring(start, p);
    p = skipSpace(msg, p);
    StringBuilder user = new StringBuilder();
    if (config.playerNameSpaces() && p < n && msg.charAt(p) == '"') {
      while (p < n && (msg.charAt(p) == '"' || CLocale.isSpace(msg.charAt(p)))) {
        p++;
      }
      while (p < n && msg.charAt(p) != '"') {
        while (p < n && !CLocale.isSpace(msg.charAt(p)) && msg.charAt(p) != '"') {
          user.append(msg.charAt(p++));
        }
        if (p < n && msg.charAt(p) == '"') {
          break;
        }
        p = skipSpace(msg, p);
        if (p < n && msg.charAt(p) != '"') {
          user.append(' ');
        }
      }
      while (p < n && msg.charAt(p) == '"') {
        p++;
      }
    } else {
      while (p < n && !CLocale.isSpace(msg.charAt(p))) {
        user.append(msg.charAt(p++));
      }
    }
    p = skipSpace(msg, p);
    start = p;
    while (p < n && !CLocale.isSpace(msg.charAt(p))) {
      p++;
    }
    return new String[] {command, user.toString(), msg.substring(start, p)};
  }

  private static int skipSpace(String s, int p) {
    while (p < s.length() && CLocale.isSpace(s.charAt(p))) {
      p++;
    }
    return p;
  }

  /** {@code connect_player}: the player, if the password fits; its {@code Last} becomes now. */
  private MushObject connectPlayer(String name, String password) {
    MushObject player = ObjectMatching.lookupPlayer(db, null, name, false);
    if (player == null || !Players.checkPassword(player, password)) {
      return null;
    }
    Instant now = db.clock().instant();
    player.setAttribute(BuiltinAttributes.LAST, CTime.ctime(now, db.clock().getZone()));
    return player;
  }

  private int connectedCount() {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.connected) {
        count++;
      }
    }
    return count;
  }

  private int connectionsOf(MushObject player) {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.connected && d.player == player) {
        count++;
      }
    }
    return count;
  }

  /** {@code announce_connect}. */
  private void announceConnect(MushObject player, Descriptor d) {
    recordPlayers = Math.max(recordPlayers, connectedCount());
    player.addFlag(Flag.CONNECTED);
    if (d.puebloClient) {
      player.addFlag(Flag.HTML);
    }
    boolean ansi = config.ansiColors();
    if (!config.motdMessage().isEmpty()) {
      rawNotify(
          player,
          ansi
              ? "\n" + HILITE + "MOTD:" + Ansi.NORMAL + " " + config.motdMessage() + "\n"
              : "\nMOTD: " + config.motdMessage() + "\n");
    }
    if (AttributeAccess.isWizard(db, player) && !config.wizardMotdMessage().isEmpty()) {
      rawNotify(
          player,
          ansi
              ? HILITE + "WIZMOTD:" + Ansi.NORMAL + " " + config.wizardMotdMessage() + "\n"
              : "WIZMOTD: " + config.wizardMotdMessage() + "\n");
    }
    AttributeValue pageLock = player.getAttribute(BuiltinAttributes.LPAGE);
    if (pageLock != null && !pageLock.text().isEmpty()) {
      rawNotify(player, "Your PAGE LOCK is set.  You may be unable to receive some pages.");
    }
    String message;
    if (connectionsOf(player) < 2) {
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
    if (player.hasFlag(Flag.SUSPECT)) {
      broadcast(Flag.WIZARD, "[Suspect] " + player.getName() + " has connected.");
    }
  }

  /** {@code announce_disconnect}. */
  private void announceDisconnect(MushObject player) {
    if (player.hasFlag(Flag.SUSPECT)) {
      broadcast(Flag.WIZARD, "[Suspect] " + player.getName() + " has disconnected.");
    }
    if (connectionsOf(player) < 2) {
      announce(player, player.getName() + " has disconnected.");
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has disconnected.");
      player.removeFlag(Flag.CONNECTED);
      player.removeFlag(Flag.HTML);
    } else {
      announce(player, player.getName() + " has partially disconnected.");
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has partially disconnected.");
    }
  }

  /** The connect/disconnect {@code notify_check}: the player's surroundings, as the enactor. */
  private void announce(MushObject player, String message) {
    int key = Notify.INV;
    boolean hidden = player.hasFlag(Flag.DARK) && canHide(player);
    if (!player.getLocation().equals(DbRef.NOTHING) && !hidden) {
      key |= Notify.NBR | Notify.NBR_EXITS | Notify.LOC | Notify.FWDLIST;
    }
    ExecutionContext ctx = processor.context(player);
    Notify.notifyCheck(ctx, player, player, message, key);
  }

  /** {@code Can_Hide}. */
  private boolean canHide(MushObject player) {
    return player.hasPower(Power.HIDE) || AttributeAccess.isWizard(db, player);
  }

  /** {@code raw_broadcast}: to every logged-in connection whose player has {@code flag}. */
  private void broadcast(Flag flag, String message) {
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.connected && d.player.hasFlag(flag)) {
        queueString(d, message);
        d.queueRaw("\r\n");
        d.flush();
      }
    }
  }

  // --- ending connections ----------------------------------------------------------------------

  /** {@code shutdownsock}. */
  void shutdownSocket(Descriptor d, Reason reason) {
    if (d.closed) {
      return;
    }
    if (d.connected) {
      if (reason != Reason.LOGOUT && reason != Reason.SOCKDIED) {
        d.queueWrite(files.get(TextFiles.Kind.QUIT));
      }
      announceDisconnect(d.player);
    } else if (reason == Reason.LOGOUT) {
      reason = Reason.QUIT;
    }
    d.flush();
    d.outputPrefix = null;
    d.outputSuffix = null;
    if (reason == Reason.LOGOUT) {
      d.connected = false;
      d.connectedAt = now();
      d.retriesLeft = config.retryLimit();
      d.commandCount = 0;
      d.player = null;
      d.doing = "";
      d.quota = config.commandQuotaMax();
      d.lastTime = 0;
      d.inputTotal = d.inputSize;
      d.outputTotal = 0;
      welcome(d);
      return;
    }
    d.closed = true;
    try {
      d.channel.close();
    } catch (IOException e) {
      // already gone
    }
    d.clearQueues();
    descriptors.remove(d);
  }

  // --- output ----------------------------------------------------------------------------------

  /** {@code raw_notify}: {@code message} and a CRLF to each of the player's connections. */
  void rawNotify(DbRef target, String message) {
    MushObject player = db.get(target);
    if (player != null) {
      rawNotify(player, message);
    }
  }

  /** {@code raw_notify_html}: to an HTML player's connections, as it is -- no line ending. */
  void rawNotifyHtml(DbRef target, String message) {
    MushObject player = db.get(target);
    if (player == null
        || message.isEmpty()
        || !player.hasFlag(Flag.CONNECTED)
        || !player.hasFlag(Flag.HTML)) {
      return;
    }
    for (Descriptor d : descriptors) {
      if (d.connected && d.player == player) {
        queueString(d, message);
      }
    }
  }

  private void rawNotify(MushObject player, String message) {
    if (message.isEmpty() || !player.hasFlag(Flag.CONNECTED)) {
      return;
    }
    for (Descriptor d : descriptors) {
      if (d.connected && d.player == player) {
        queueString(d, message);
        d.queueRaw("\r\n");
      }
    }
  }

  /**
   * {@code queue_string}: with {@code ansi_colors} on, a player without the ANSI flag gets the
   * codes stripped (a connection not logged in reads player #0, never ANSI). Not yet: NOBLEED's
   * {@code normal_to_white}.
   */
  void queueString(Descriptor d, String text) {
    String out = text;
    if (config.ansiColors()
        && (d.player == null || !d.player.hasFlag(Flag.ANSI))
        && text.indexOf('\033') >= 0) {
      out = Ansi.strip(text);
    }
    d.queueWrite(out.getBytes(db.text().charset()));
  }
}
