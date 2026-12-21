package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.AccessDirectives;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CronCommands;
import com.github.unchuckable.jmush.command.Destruction;
import com.github.unchuckable.jmush.command.DumpCommands;
import com.github.unchuckable.jmush.command.Guests;
import com.github.unchuckable.jmush.command.Looking;
import com.github.unchuckable.jmush.command.QueueRunner;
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
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.LoginData;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.Verbs;
import com.github.unchuckable.jmush.mushcode.functions.builtin.InfoFunctions;
import com.github.unchuckable.jmush.relay.Frames;
import com.github.unchuckable.jmush.relay.Handshake;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.event.Level;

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
 * <p>Not yet: hostname lookups.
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
      Arrays.stream(LoggedOutCommand.values())
          .collect(Collectors.toUnmodifiableMap(Enum::name, Function.identity()));

  /** {@code MBUF_SIZE}: a longer connect line is no connect at all. */
  private static final int MBUF_SIZE = 400;

  /** As many clients as may come back at once after a restart without waiting. */
  private static final int RELAY_BACKLOG = 1024;

  /** How long a restart waits for the relay to let go of the connections. */
  private static final long HAND_OVER_MILLIS = 2000;

  /** More relay connections than this in the handshake at once are turned away. */
  private static final int MAX_ARRIVALS = 2048;

  /** Refused relay connections are logged once in this time. */
  private static final long REFUSAL_LOG_MILLIS = 60_000;

  /** A relay connection still in the {@link Handshake}. */
  private static final class Arrival {
    final SocketChannel channel;
    final SelectionKey key;
    final String nonce = Handshake.nonce();
    final long since = millis();
    final StringBuilder line = new StringBuilder();

    Arrival(SocketChannel channel, SelectionKey key) {
      this.channel = channel;
      this.key = key;
    }
  }

  /** A relay connection after our CLOSE, until the relay closes it too. */
  private record Ending(SocketChannel channel, SelectionKey key, String session, long since) {}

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

  // the relay's side: its listening socket, connections in the handshake and after their end
  private byte[] relaySecret;
  private ServerSocketChannel relayListener;
  private SelectionKey relayListenerKey;
  private final List<Arrival> arrivals = new ArrayList<>();
  private final List<Ending> endings = new ArrayList<>();
  private long lastRefusal = millis() - REFUSAL_LOG_MILLIS;

  /** Sessions that are over, until the relay is known to have heard. */
  private final Set<String> closedSessions = new HashSet<>();

  /** How long a session waits for the relay, after a restart or a lost connection. */
  long sessionWait = 60_000;

  long heartbeat = Frames.HEARTBEAT_MILLIS;
  long silence = Frames.SILENCE_MILLIS;

  private RestartState restored;
  private RestartState handedOver;
  private boolean restarting;
  private boolean crashed;

  /** A signal asks for the next server ({@link #terminate}). */
  private volatile boolean terminating;

  private volatile boolean shutdown;
  private int nextNumber = 1;
  private long lastSecond;
  // mudstate.check_counter: when the next automatic @dbck is due (epoch seconds)
  private long checkCounter;
  // mudstate.dump_counter: when the next checkpoint dump is due (epoch seconds)
  private long dumpCounter;

  // mudstate.idle_counter: the next check_idle
  private long idleCounter;
  // mudstate.events_counter: the next minute check_cron looks at (epoch seconds)
  private long eventsCounter;
  private final QueueRunner queue;

  /** {@code mudstate.record_players}. */
  int recordPlayers;

  public GameServer(CommandProcessor processor, TextFiles files) {
    this.processor = processor;
    this.db = processor.database();
    this.config = db.config();
    this.files = files;
    this.who = new WhoList(this);
    this.queue = new QueueRunner(processor);
    db.setConnections(this);
    processor.setSink(
        new CommandState.Sink() {
          @Override
          public void notify(DbRef target, String message) {
            rawNotify(target, message);
          }

          @Override
          public void notifyNewline(DbRef target) {
            MushObject player = db.get(target);
            for (Descriptor d : descriptors) {
              if (d.player != null && d.player == player) {
                queueLine(d, "");
              }
            }
          }

          @Override
          public void notifyHtml(DbRef target, String message) {
            rawNotifyHtml(target, message);
          }
        });
  }

  /** Opens the listening socket ({@code make_socket}); returns the port it got. */
  public int bind(SocketAddress address) throws IOException {
    openSelector();
    listener = ServerSocketChannel.open();
    listener.bind(address);
    listener.configureBlocking(false);
    listenerKey = listener.register(selector, SelectionKey.OP_ACCEPT);
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  private void openSelector() throws IOException {
    if (selector == null) {
      selector = Selector.open();
    }
  }

  /**
   * Listens on {@code address} for a {@code relay.Relay} that knows {@code secret} ({@code
   * relay_listen}); returns the port it got.
   */
  public int bindRelay(SocketAddress address, byte[] secret) throws IOException {
    openSelector();
    relaySecret = secret.clone();
    relayListener = ServerSocketChannel.open();
    relayListener.bind(address, RELAY_BACKLOG);
    relayListener.configureBlocking(false);
    relayListenerKey = relayListener.register(selector, SelectionKey.OP_ACCEPT);
    return ((InetSocketAddress) relayListener.getLocalAddress()).getPort();
  }

  /** A clock for the relay's connections: only differences mean anything. */
  static long millis() {
    return System.nanoTime() / 1_000_000;
  }

  /** Takes over {@code state}'s sessions ({@code load_restart_db}). Call it before {@link #run}. */
  public void restore(RestartState state) {
    restored = state;
    db.setStartTimes(
        Instant.ofEpochSecond(state.startTime()), db.clock().instant(), state.restarts() + 1);
    db.setDoingHeader(state.doingHeader());
    recordPlayers = state.recordPlayers();
    closedSessions.addAll(state.closed());
    for (RestartState.Session s : state.sessions()) {
      MushObject player = RestartState.playerOf(db, s);
      if (s.player() >= 0 && player == null) {
        closedSessions.add(s.key());
        continue;
      }
      Descriptor d = new Descriptor(null, s.key(), s.address(), s.number(), config.outputLimit());
      d.startLogin(s.connectedAt(), config.retryLimit(), config.commandQuotaMax());
      d.player = player;
      d.lastTime = s.lastTime();
      d.commandCount = s.commandCount();
      d.timeout = s.timeout();
      d.inetAddress = parseAddress(s.address());
      d.hostInfo = s.hostInfo();
      d.autoDark = s.autoDark();
      d.puebloClient = s.puebloClient();
      d.gone = s.gone();
      d.awaySince = millis();
      d.doing = s.doing();
      d.outputPrefix = s.outputPrefix();
      d.outputSuffix = s.outputSuffix();
      d.received = s.received();
      d.restoreSent(s.sentAcked(), s.sent());
      d.queueWrite(s.output());
      d.receive(s.input(), s.input().length);
      descriptors.add(d);
      nextNumber = Math.max(nextNumber, s.number() + 1);
    }
    state.markConnected(db);
  }

  /** After {@link #run}: what the next server gets if this one ended for {@code @restart}. */
  public Optional<RestartState> handedOver() {
    return Optional.ofNullable(handedOver);
  }

  @Override
  public boolean canRestart() {
    return relayListener != null;
  }

  @Override
  public void restart() {
    if (canRestart()) {
      restarting = true;
      shutdown();
    }
  }

  /**
   * Someone wants this process gone: behind a relay with sessions the next server takes over, as
   * after {@code @restart}; otherwise {@link #shutdown}. Callable from any thread.
   */
  public void terminate() {
    terminating = true;
    Selector s = selector;
    if (s != null) {
      s.wakeup();
    }
  }

  /** Stops {@link #run} soon; callable from any thread. */
  @Override
  public void shutdown() {
    shutdown = true;
    Selector s = selector;
    if (s != null) {
      s.wakeup();
    }
  }

  /** {@code shovechars}: runs until {@link #shutdown}. Call {@link #bind} first. */
  public void run() throws IOException {
    Throwable failure = null;
    try {
      // game.c: a dbck before the startups, then every check_interval from check_offset on
      automaticDbck();
      long start = db.clock().instant().getEpochSecond();
      checkCounter =
          start + (config.checkOffset() == 0 ? config.checkInterval() : config.checkOffset());
      dumpCounter =
          start + (config.dumpOffset() == 0 ? config.dumpInterval() : config.dumpOffset());
      idleCounter = start + config.idleInterval();
      // init_timer: the beginning of the next minute
      eventsCounter = start + (60 - start % 60);
      runStartups();
      if (restored != null) {
        broadcastAll("GAME: Restart finished.");
        restored = null;
      }
      loop();
    } catch (RuntimeException | Error e) {
      failure = e;
      failed();
      throw e;
    } finally {
      closeDown(failure);
    }
  }

  /**
   * C's {@code sighandler} for a fatal signal: whatever was running may have left the database half
   * changed, so nothing of it is kept. With {@code signal_action default} and a relay the sessions
   * go to the next server, which starts from the last checkpoint ({@code Main} doesn't dump);
   * otherwise everyone is disconnected.
   */
  private void failed() {
    if (canRestart() && !config.signalActionExit()) {
      restarting = true;
      crashed = true;
      try {
        broadcastAll("GAME: Fatal error caught, restarting with previous database.");
      } catch (RuntimeException | Error ignored) {
        // the restart matters more than the message
      }
    }
  }

  /** Whether {@link #run} failed and handed the sessions over for a restart from the checkpoint. */
  public boolean crashed() {
    return crashed;
  }

  private void loop() throws IOException {
    long lastSlice = System.nanoTime();
    while (!shutdown) {
      if (terminating) {
        if (canRestart() && descriptors.stream().anyMatch(d -> d.session != null)) {
          DumpCommands.restartOnSignal(processor.context(db.get(Database.GOD)));
        } else {
          shutdown();
        }
      }
      lastSlice = updateQuotas(lastSlice, System.nanoTime());
      processCommands();
      if (shutdown) {
        break;
      }
      for (Descriptor d : List.copyOf(descriptors)) {
        if (d.gone && d.input.isEmpty()) {
          shutdownSocket(d, Reason.SOCKDIED);
        }
      }
      boolean pendingInput = false;
      for (Descriptor d : descriptors) {
        if (d.key == null) {
          continue; // the relay isn't back
        }
        int ops = (d.input.isEmpty() ? SelectionKey.OP_READ : 0);
        if (ops == 0) {
          d.lastHeard = millis(); // we aren't listening
        }
        if (d.gone) {
          ops = 0;
        }
        if (d.hasOutput()) {
          ops |= SelectionKey.OP_WRITE;
        }
        d.key.interestOps(ops);
        pendingInput |= !d.input.isEmpty();
      }
      // dispatch(): do_second once a second
      long now = db.clock().instant().getEpochSecond();
      boolean tick = now != lastSecond;
      if (tick) {
        lastSecond = now;
        db.queue().second(db, now);
        if (db.isEnabled(ControlFlag.CLEANING) && checkCounter <= now) {
          checkCounter = config.checkInterval() + now;
          automaticDbck();
        }
        if (db.isEnabled(ControlFlag.CHECKPOINTING) && dumpCounter <= now) {
          dumpCounter = config.dumpInterval() + now;
          DumpCommands.checkpoint(processor.context(db.get(Database.GOD)));
        }
        if (db.isEnabled(ControlFlag.IDLECHECKING) && idleCounter <= now) {
          idleCounter = config.idleInterval() + now;
          checkIdle(now);
        }
        if (db.isEnabled(ControlFlag.EVENTCHECKING) && now >= eventsCounter) {
          CronCommands.check(processor, eventsCounter);
          eventsCounter += 60;
        }
      }
      // que_next(), at most the second until C's next alarm (the timers above), and the next
      // timeslice when throttled input is waiting
      long timeout = Math.min(db.queue().nextTimeout(now), 1) * 1000L;
      if (pendingInput) {
        timeout =
            Math.min(
                timeout,
                Math.max(
                    1,
                    (lastSlice + config.timeslice() * 1_000_000L - System.nanoTime())
                        / 1_000_000L));
      }
      int found = timeout <= 0 ? selector.selectNow() : selector.select(timeout);
      // do_top: a chunk of the queue, a bigger one when nothing arrived
      if (found == 0) {
        if (config.queueIdleChunk() != 0) {
          queue.runTop(config.queueIdleChunk());
        }
      } else {
        queue.runTop(config.queueActiveChunk());
      }
      Set<SelectionKey> ready = selector.selectedKeys();
      if (ready.contains(listenerKey) && listenerKey.isAcceptable()) {
        accept();
      }
      if (relayListenerKey != null && ready.contains(relayListenerKey)) {
        acceptRelay();
      }
      for (Arrival arrival : List.copyOf(arrivals)) {
        if (ready.contains(arrival.key)) {
          greet(arrival);
        }
      }
      readEndings(ready);
      // in descriptor-list order, as C; a copy, since a failed socket leaves the list
      for (Descriptor d : List.copyOf(descriptors)) {
        SelectionKey key = d.key;
        if (key == null || !ready.contains(key) || d.closed) {
          continue;
        }
        if (d.session == null) {
          if (key.isReadable()) {
            undoAutoDark(d);
            if (!read(d)) {
              shutdownSocket(d, Reason.SOCKDIED);
              continue;
            }
          }
          if (key.isValid() && key.isWritable() && !d.flush()) {
            shutdownSocket(d, Reason.SOCKDIED);
          }
        } else if ((key.isReadable() && !readSession(d)) || (key.isWritable() && !d.flush())) {
          detach(d);
        }
      }
      // after reading: what came while this thread was busy isn't silence
      if (tick) {
        checkRelay();
      }
      ready.clear();
    }
  }

  /**
   * {@code close_sockets}: the end of {@link #run}, however it ends. Every step is tried, so the
   * sessions are handed over even if closing something else fails. After a {@code failure} nothing
   * runs softcode or module hooks on the half-changed database: connections just close, and
   * whatever goes wrong here is added to the failure instead of replacing it.
   */
  private void closeDown(Throwable failure) throws IOException {
    List<Exception> problems = new ArrayList<>();
    if (relayListener != null) {
      // first, so the relay waits for the next server instead of coming back to this one
      attempt(problems, relayListener::close);
      for (Arrival arrival : arrivals) {
        closeQuietly(arrival.channel);
      }
    }
    // close_sockets(0, "Going down - Bye")
    for (Descriptor d : List.copyOf(descriptors)) {
      if (!restarting || d.session == null) {
        attempt(
            problems,
            () -> {
              queueLine(d, "Going down - Bye");
              if (failure == null) {
                shutdownSocket(d, Reason.GOING_DOWN);
              } else {
                closeAfterFailure(d);
              }
            });
      }
    }
    attempt(problems, this::handOver);
    if (listener != null) {
      attempt(problems, listener::close);
    }
    attempt(problems, selector::close);
    if (failure != null) {
      problems.forEach(failure::addSuppressed);
    } else if (!problems.isEmpty()) {
      Exception first = problems.getFirst();
      problems.stream().skip(1).forEach(first::addSuppressed);
      if (first instanceof IOException io) {
        throw io;
      }
      throw (RuntimeException) first;
    }
  }

  /** A step of {@link #closeDown}. */
  private interface Step {
    void run() throws IOException;
  }

  private static void attempt(List<Exception> problems, Step step) {
    try {
      step.run();
    } catch (IOException | RuntimeException e) {
      problems.add(e);
    }
  }

  /** {@link #shutdownSocket} without the disconnect's announcements, hooks and attributes. */
  private void closeAfterFailure(Descriptor d) {
    d.flush();
    d.closed = true;
    if (d.session != null && d.sendClose()) {
      end(d.channel, d.key, d.session);
    } else {
      if (d.session != null) {
        closedSessions.add(d.session);
      }
      if (d.channel != null) {
        closeQuietly(d.channel);
      }
    }
    d.clearQueues();
    descriptors.remove(d);
  }

  /**
   * {@code dump_restart_db}: ends this side of every relay connection, takes in what the relay had
   * still sent, and records the sessions. Nobody is told anything: their connections live on.
   * Without a restart it only lets the relay hear the last CLOSEs.
   */
  private void handOver() throws IOException {
    Set<Descriptor> open = new HashSet<>();
    for (Descriptor d : descriptors) {
      if (d.channel != null) {
        d.ping();
        d.flush();
        try {
          d.channel.shutdownOutput();
          d.key.interestOps(SelectionKey.OP_READ);
          open.add(d);
        } catch (IOException e) {
          closeQuietly(d.channel);
        }
      }
    }
    long start = millis();
    while (!open.isEmpty() || !endings.isEmpty()) {
      long left = HAND_OVER_MILLIS - (millis() - start);
      if (left <= 0) {
        break;
      }
      selector.select(left);
      Set<SelectionKey> ready = selector.selectedKeys();
      for (Descriptor d : List.copyOf(open)) {
        if (ready.contains(d.key) && !readSession(d)) {
          closeQuietly(d.channel);
          open.remove(d);
        }
      }
      readEndings(ready);
      ready.clear();
    }
    for (Ending ending : endings) {
      closeQuietly(ending.channel());
    }
    if (!restarting) {
      return;
    }
    List<RestartState.Session> sessions = new ArrayList<>();
    for (Descriptor d : descriptors) {
      if (d.channel != null) {
        detach(d);
      }
      sessions.add(
          new RestartState.Session(
              d.session,
              d.address,
              d.number,
              d.player == null ? -1 : d.player.getDbRef().number(),
              d.player == null ? null : d.player.getName(),
              d.connectedAt,
              d.lastTime,
              d.commandCount,
              d.timeout,
              d.hostInfo,
              d.autoDark,
              d.puebloClient,
              d.gone,
              d.doing,
              d.outputPrefix,
              d.outputSuffix,
              d.received,
              d.sentAcked,
              d.sentOutput(),
              d.unreadInput(),
              d.unsentOutput()));
    }
    handedOver =
        new RestartState(
            db.startTime().getEpochSecond(),
            db.restarts(),
            db.doingHeader(),
            recordPlayers,
            sessions,
            List.copyOf(closedSessions));
  }

  private void broadcastAll(String message) {
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.isConnected()) {
        queueLine(d, message);
        d.flush();
      }
    }
  }

  private void acceptRelay() throws IOException {
    for (SocketChannel channel = relayListener.accept();
        channel != null;
        channel = relayListener.accept()) {
      if (arrivals.size() >= MAX_ARRIVALS) {
        closeQuietly(channel);
        continue;
      }
      try {
        channel.configureBlocking(false);
        channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
        channel.setOption(StandardSocketOptions.SO_SNDBUF, Frames.SOCKET_BUFFER);
        Arrival arrival = new Arrival(channel, channel.register(selector, SelectionKey.OP_READ));
        say(channel, Handshake.VERSION + " " + arrival.nonce);
        arrivals.add(arrival);
      } catch (IOException e) {
        closeQuietly(channel);
      }
    }
  }

  /** A line of the handshake, which a new connection always has room for. */
  private static void say(SocketChannel channel, String line) throws IOException {
    ByteBuffer bytes = ByteBuffer.wrap((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
    channel.write(bytes);
    if (bytes.hasRemaining()) {
      throw new IOException("no room");
    }
  }

  /** Reads {@code arrival}'s line, no further; with the right proof it becomes a connection. */
  private void greet(Arrival arrival) {
    ByteBuffer one = ByteBuffer.allocate(1);
    try {
      while (true) {
        int got = arrival.channel.read(one.clear());
        if (got < 0) {
          throw new IOException("closed");
        }
        if (got == 0) {
          return;
        }
        char c = (char) (one.get(0) & 0xff);
        if (c == '\n') {
          arrivals.remove(arrival);
          welcomeSession(arrival);
          return;
        }
        arrival.line.append(c);
        if (arrival.line.length() > Handshake.MAX_LINE) {
          throw new IOException("not a relay");
        }
      }
    } catch (IOException e) {
      arrivals.remove(arrival);
      closeQuietly(arrival.channel);
    }
  }

  /** A relay session: one that is or was here already, one that's over, or a new client. */
  private void welcomeSession(Arrival arrival) throws IOException {
    String[] words = arrival.line.toString().split(" ");
    if (words.length != 6
        || !words[0].equals(Handshake.VERSION)
        || !Handshake.matches(
            Handshake.relayProof(
                relaySecret, arrival.nonce, words[1], words[2], words[3], words[4]),
            words[5])) {
      if (millis() - lastRefusal >= REFUSAL_LOG_MILLIS) {
        lastRefusal = millis();
        GameLog.at(config, LogCategory.SECURITY, Level.WARN)
            .addKeyValue("address", arrival.channel.getRemoteAddress())
            .log("refused a relay connection: it doesn't know the secret");
      }
      throw new IOException("not our relay");
    }
    String session = words[2];
    Descriptor known = null;
    for (Descriptor d : descriptors) {
      if (session.equals(d.session)) {
        known = d;
      }
    }
    String received = Long.toString(known == null ? Handshake.NEW_SESSION : known.received);
    String proof = Handshake.serverProof(relaySecret, arrival.nonce, words[1], session, received);
    say(arrival.channel, Handshake.VERSION + " " + received + " " + proof);
    if (known != null) {
      if (known.channel != null) {
        detach(known); // the relay has noticed first that the old connection is dead
      }
      known.resume(Handshake.count(words[4]));
      known.attach(arrival.channel, arrival.key, millis());
      known.flush(); // at once: what is begun isn't dropped
      return;
    }
    if (closedSessions.contains(session)) {
      arrival.channel.write(Frames.close());
      end(arrival.channel, arrival.key, session);
      return;
    }
    connect(arrival.channel, arrival.key, session, parseAddress(words[3]), words[3]);
  }

  /** {@code d}'s relay connection is lost; the session waits for the next one. */
  private static void detach(Descriptor d) {
    closeQuietly(d.channel);
    d.detach(millis());
  }

  /**
   * After CLOSE: waits for the relay to close, since closing first with something of the client's
   * unread would make TCP forget what's still on the way.
   */
  private void end(SocketChannel channel, SelectionKey key, String session) {
    closedSessions.add(session);
    try {
      channel.shutdownOutput();
      key.interestOps(SelectionKey.OP_READ);
      endings.add(new Ending(channel, key, session, millis()));
    } catch (IOException e) {
      closeQuietly(channel);
    }
  }

  private void readEndings(Set<SelectionKey> ready) {
    for (Ending ending : List.copyOf(endings)) {
      if (!ready.contains(ending.key())) {
        continue;
      }
      try {
        if (ending.channel().read(readBuffer.clear()) >= 0) {
          continue;
        }
        closedSessions.remove(ending.session());
      } catch (IOException e) {
        // whether it heard is open: the session stays in closedSessions
      }
      endings.remove(ending);
      closeQuietly(ending.channel());
    }
  }

  /** Once a second: signs of life, and giving up on connections and sessions without any. */
  private void checkRelay() {
    long now = millis();
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.session == null) {
        continue;
      }
      if (d.channel == null) {
        if (now - d.awaySince > sessionWait) {
          shutdownSocket(d, Reason.SOCKDIED);
        }
      } else if (now - d.lastHeard > silence) {
        detach(d);
      } else if (now - d.lastSent >= heartbeat && !d.hasOutput()) {
        d.ping();
      }
    }
    for (Arrival arrival : List.copyOf(arrivals)) {
      if (now - arrival.since > Frames.HANDSHAKE_MILLIS) {
        arrivals.remove(arrival);
        closeQuietly(arrival.channel);
      }
    }
    for (Ending ending : List.copyOf(endings)) {
      if (now - ending.since() > Frames.HANDSHAKE_MILLIS) {
        endings.remove(ending);
        closeQuietly(ending.channel());
      }
    }
  }

  private static InetAddress parseAddress(String address) {
    try {
      return InetAddress.getByName(address); // a literal: no lookup
    } catch (UnknownHostException e) {
      return null;
    }
  }

  private static void closeQuietly(SocketChannel channel) {
    try {
      channel.close();
    } catch (IOException e) {
      // already gone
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
        if (restarting) {
          return; // the next server's
        }
        if (d.closed || d.quota <= 0 || d.input.isEmpty()) {
          continue;
        }
        d.quota--;
        processed++;
        String line = d.nextLine();
        d.lastTime = now();
        if (GameLog.enabled(config, LogCategory.KEYBOARD_COMMANDS)) {
          GameLog.at(config, LogCategory.KEYBOARD_COMMANDS)
              .addKeyValue("descriptor", d.number)
              .addKeyValue("address", d.address)
              .addKeyValue("line", line)
              .log("typed");
        }
        if (d.program != null) {
          handleProgram(d, line);
        } else {
          doCommand(d, line);
        }
      }
    } while (processed > 0);
  }

  private void accept() throws IOException {
    SocketChannel channel = listener.accept();
    if (channel == null) {
      return;
    }
    channel.configureBlocking(false);
    InetAddress inetAddress =
        channel.getRemoteAddress() instanceof InetSocketAddress inet ? inet.getAddress() : null;
    String address =
        inetAddress != null
            ? inetAddress.getHostAddress()
            : String.valueOf(channel.getRemoteAddress());
    connect(channel, channel.register(selector, SelectionKey.OP_READ), null, inetAddress, address);
  }

  /** {@code new_connection}: a client on {@code channel}, its own or the relay's for it. */
  private void connect(
      SocketChannel channel,
      SelectionKey key,
      String session,
      InetAddress inetAddress,
      String address) {
    if (inetAddress != null
        && (SiteRule.check(config.accessSites(), inetAddress) & SiteRule.FORBIDDEN) != 0) {
      GameLog.at(config, LogCategory.SECURITY)
          .addKeyValue("address", address)
          .log("refused a connection from a forbidden site");
      // new_connection: fcache_rawdump of the badsite file, and the socket is closed
      try {
        byte[] file = files.get(TextFiles.Kind.BADSITE);
        ByteBuffer badsite = session == null ? ByteBuffer.wrap(file) : Frames.data(file);
        for (int tries = 0; badsite.hasRemaining() && tries < 100; tries++) {
          if (channel.write(badsite) < 0) {
            break;
          }
        }
        if (session != null) {
          channel.write(Frames.close());
          end(channel, key, session);
          return;
        }
      } catch (IOException e) {
        // gone already
      }
      closeQuietly(channel);
      return;
    }
    Descriptor d = new Descriptor(channel, session, address, nextNumber++, config.outputLimit());
    d.inetAddress = inetAddress;
    d.hostInfo = hostInfo(d);
    // initializesock
    d.startLogin(now(), config.retryLimit(), config.commandQuotaMax());
    d.attach(channel, key, millis());
    descriptors.add(0, d);
    GameLog.at(config, LogCategory.NETWORK)
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", address)
        .addKeyValue("relayed", session != null)
        .log("connection opened");
    welcome(d);
  }

  /** Reads what the relay sends; false if the connection is lost. */
  private boolean readSession(Descriptor d) {
    try {
      if (d.channel.read(readBuffer.clear()) < 0) {
        return false;
      }
      d.lastHeard = millis();
      if (d.receiveFrames(readBuffer.flip())) {
        undoAutoDark(d);
      }
      return true;
    } catch (IOException e) {
      return false;
    }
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

  /** {@code handle_prog}'s prompt, ended by telnet's GOAHEAD. */
  private static final String PROGRAM_PROMPT = "> \377\371";

  /**
   * {@code handle_prog}: {@code line} answers the player's {@code @program} -- its commands are
   * queued for the programmer, caused by the player, with the line as {@code %0} -- which ends it
   * on all the player's connections. After a {@code |} the line is an ordinary command, and the
   * prompt returns if the connection is still in the program.
   */
  private void handleProgram(Descriptor d, String line) {
    if (line.startsWith("|")) {
      doCommand(d, line.substring(1));
      if (!d.closed && d.program != null) {
        d.queueRaw(PROGRAM_PROMPT);
      }
      return;
    }
    MushObject player = d.player;
    Program program = d.program;
    String commands = AttributeAccess.get(player, BuiltinAttributes.PROGCMD).text();
    endProgram(player);
    MushObject programmer = db.get(program.programmer());
    if (MushObject.isGood(programmer)) {
      Queue.waitQue(
          processor.context(programmer),
          programmer,
          player,
          0,
          null,
          null,
          commands,
          List.of(line),
          program.registers());
    }
  }

  @Override
  public Program program(MushObject player) {
    for (Descriptor d : descriptors) {
      if (d.player == player && d.program != null) {
        return d.program;
      }
    }
    return null;
  }

  @Override
  public void startProgram(MushObject player, Program program) {
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        d.program = program;
        d.queueRaw(PROGRAM_PROMPT);
      }
    }
  }

  @Override
  public void endProgram(MushObject player) {
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        d.program = null;
      }
    }
    player.setAttribute(BuiltinAttributes.PROGCMD, "");
  }

  /** {@code do_command}: a line from {@code d}. */
  void doCommand(Descriptor d, String command) {
    int space = CLocale.skipNonSpace(command, 0);
    LoggedOutCommand loggedOut =
        d.isConnected() ? null : LOGGED_OUT.get(command.substring(0, space));
    if (loggedOut == null && !d.isConnected()) {
      checkConnect(d, command);
      return;
    }
    d.commandCount++;
    // OUTPUTPREFIX and OUTPUTSUFFIX themselves aren't wrapped
    boolean fix =
        loggedOut != LoggedOutCommand.OUTPUTPREFIX && loggedOut != LoggedOutCommand.OUTPUTSUFFIX;
    if (fix && d.outputPrefix != null) {
      queueLine(d, d.outputPrefix);
    }
    if (loggedOut == null) {
      processor.typed(d.player, command);
    } else if (!AccessDirectives.mayUseLoggedOut(db, loggedOut.name())) {
      queueLine(d, Matching.NOPERM_MESSAGE);
    } else {
      perform(d, loggedOut, space < command.length() ? command.substring(space + 1) : "");
    }
    if (fix && !d.closed && d.outputSuffix != null) {
      queueLine(d, d.outputSuffix);
    }
  }

  @Override
  public void warpTimer(Timer timer, int seconds) {
    switch (timer) {
      case DUMP -> dumpCounter -= seconds;
      case CHECK -> checkCounter -= seconds;
      case EVENTS -> eventsCounter -= seconds;
      case IDLE -> idleCounter -= seconds;
    }
  }

  @Override
  public int timerRemaining(Timer timer) {
    long now = now();
    return switch (timer) {
      case DUMP -> (int) (dumpCounter - now);
      case CHECK -> (int) (checkCounter - now);
      case EVENTS -> (int) (eventsCounter - now);
      case IDLE -> (int) (idleCounter - now);
    };
  }

  @Override
  public List<Connected> connected() {
    List<Connected> connected = new ArrayList<>();
    for (Descriptor d : descriptors) {
      if (d.isConnected()) {
        connected.add(new Connected(d.player, d.number, d.connectedAt, d.lastTime));
      }
    }
    return connected;
  }

  /** {@code d->timeout}: the player's {@code Timeout} attribute, else {@code idle_timeout}. */
  private int timeoutFor(MushObject player) {
    int timeout =
        CNumbers.atoi(AttributeAccess.getInherited(db, player, BuiltinAttributes.TIMEOUT).text());
    return timeout > 0 ? timeout : config.idleTimeout();
  }

  @Override
  public void reloadTimeout(MushObject player) {
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        d.timeout = timeoutFor(player);
      }
    }
  }

  /**
   * {@code check_idle}: ends connections idle for too long, logged in or not. Players with the idle
   * power and wizards stay, but go DARK with {@code idle_wiz_dark}.
   */
  private void checkIdle(long now) {
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.closed) {
        continue;
      }
      if (!d.isConnected()) {
        if (now - d.connectedAt > config.connTimeout()) {
          d.queueRaw("*** Login Timeout ***\r\n");
          shutdownSocket(d, Reason.TIMEOUT);
        }
        continue;
      }
      long idle = now - d.lastTime;
      boolean mayIdle = d.player.hasPower(Power.IDLE) || AttributeAccess.isWizard(db, d.player);
      if (idle > d.timeout && !mayIdle) {
        d.queueRaw("*** Inactivity Timeout ***\r\n");
        shutdownSocket(d, Reason.TIMEOUT);
      } else if (config.idleWizDark()
          && idle > config.idleTimeout()
          && mayIdle
          && !d.player.hasFlag(Flag.DARK)) {
        d.player.addFlag(Flag.DARK);
        d.autoDark = true;
      }
    }
  }

  private static void undoAutoDark(Descriptor d) {
    if (d.autoDark) {
      d.autoDark = false;
      d.player.removeFlag(Flag.DARK);
    }
  }

  /** {@code logged_out}: the player's first connection that isn't idle does {@code command}. */
  @Override
  public void loggedOut(MushObject player, LoggedOutCommand command, String argument) {
    long now = now();
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.player == player && d.lastTime == now) {
        perform(d, command, argument);
        return;
      }
    }
  }

  @Override
  public int boot(MushObject player, String message) {
    int count = 0;
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.player == player && !d.closed) {
        if (message != null && !message.isEmpty()) {
          queueLine(d, message);
        }
        shutdownSocket(d, Reason.BOOT);
        count++;
      }
    }
    return count;
  }

  @Override
  public int bootPort(int port, boolean noGod, String message) {
    int count = 0;
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.number == port && !d.closed && !(noGod && AttributeAccess.isGod(d.player))) {
        if (message != null && !message.isEmpty()) {
          queueLine(d, message);
        }
        shutdownSocket(d, Reason.BOOT);
        count++;
      }
    }
    return count;
  }

  @Override
  public int setDoing(MushObject player, String doing) {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.player == player && d.isConnected()) {
        d.doing = doing;
        count++;
      }
    }
    return count;
  }

  @Override
  public String doing(MushObject player) {
    for (Descriptor d : descriptors) {
      if (d.player == player && d.isConnected()) {
        return d.doing;
      }
    }
    return null;
  }

  @Override
  public void sendFile(MushObject player, TextFile file) {
    TextFiles.Kind kind = TextFiles.Kind.valueOf(file.name());
    for (Descriptor d : descriptors) {
      if (d.player == player && !d.closed) {
        d.queueWrite(files.get(kind));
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
      case INFO -> info(d);
      case PUEBLOCLIENT -> {
        d.puebloClient = true;
        if (d.player != null) {
          d.player.addFlag(Flag.HTML);
        }
        queueLine(d, config.puebloMessage());
        d.queueWrite(files.get(TextFiles.Kind.HTMLCONN));
      }
    }
  }

  /**
   * {@code dump_info}: the machine-readable summary ({@code INFO}): the game's name, start time,
   * how many players are connected (DARK ones only for a connected viewer who may see hidden
   * players), the database size and the short version.
   */
  private void info(Descriptor d) {
    d.queueRaw("### Begin INFO 1\r\n");
    d.queueRaw("Name: " + config.mudName() + "\r\n");
    d.queueRaw("Uptime: " + CTime.ctime(db.startTime(), db.clock().getZone()) + "\r\n");
    boolean seeHidden = d.isConnected() && AttributeAccess.seeHidden(db, d.player);
    int count = 0;
    for (Descriptor e : descriptors) {
      if (e.isConnected() && (!e.player.hasFlag(Flag.DARK) || seeHidden)) {
        count++;
      }
    }
    d.queueRaw("Connected: " + count + "\r\n");
    d.queueRaw("Size: " + db.top() + "\r\n");
    d.queueRaw("Version: " + InfoFunctions.SHORT_VERSION + "\r\n");
    d.queueRaw("### End INFO\r\n");
  }

  /** {@code set_userstring}: leading whitespace cut; nothing left clears it. */
  private static String userString(String text) {
    String value = CLocale.stripLeading(text);
    return value.isEmpty() ? null : value;
  }

  // --- logging in ------------------------------------------------------------------------------

  /**
   * {@code welcome_user}: Pueblo's greeting (3.0 builds with PUEBLO_SUPPORT), the connect screen.
   */
  private void welcome(Descriptor d) {
    d.queueRaw(PUEBLO_SUPPORT_MSG);
    boolean registration = (d.hostInfo & SiteRule.REGISTRATION) != 0;
    d.queueWrite(files.get(registration ? TextFiles.Kind.REGISTER : TextFiles.Kind.CONNECT));
  }

  /** {@code site_check} over the access and suspect lists: the connection's {@code H_*} bits. */
  private int hostInfo(Descriptor d) {
    return d.inetAddress == null ? 0 : config.hostInfo(d.inetAddress);
  }

  /** {@code fcache_load}, for {@code @readcache}. */
  @Override
  public String reloadTextFiles() {
    return files.reload();
  }

  /** {@code check_connect}: a line from a connection not logged in. */
  private void checkConnect(Descriptor d, String msg) {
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
      boolean full = max >= 0 && connectedCount() >= max;
      MushObject player = connectPlayer(d, user, password);
      if (player == null) {
        GameLog.at(config, LogCategory.SECURITY, Level.WARN)
            .addKeyValue("name", user)
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("failed login");
        d.queueRaw(CONNECT_FAIL);
        if (--d.retriesLeft <= 0) {
          shutdownSocket(d, Reason.BADLOGIN);
        }
      } else if ((db.isEnabled(ControlFlag.LOGINS) && !full)
          || AttributeAccess.isWizard(db, player)
          || AttributeAccess.isRoyalty(player)
          || AttributeAccess.isGod(player)) {
        if (command.startsWith("cd") && AttributeAccess.isWizard(db, player)) {
          player.addFlag(Flag.DARK);
        }
        if (player.hasPower(Power.GUEST) && (d.hostInfo & SiteRule.NO_GUEST) != 0) {
          failConnection(d, TextFiles.Kind.BADSITE, config.downMotdMessage(), Reason.GAMEDOWN);
          return;
        }
        if (player.hasPower(Power.GUEST)) {
          logIn(d, player, TextFiles.Kind.GUEST);
          return;
        }
        AttributeValue last = player.getAttribute(BuiltinAttributes.LAST);
        boolean newUser = last == null || last.text().isEmpty();
        TextFiles.Kind motd = newUser ? TextFiles.Kind.NEWUSER : TextFiles.Kind.MOTD;
        if (AttributeAccess.isWizard(db, player)) {
          logIn(d, player, motd, TextFiles.Kind.WIZMOTD);
        } else {
          logIn(d, player, motd);
        }
      } else if (!db.isEnabled(ControlFlag.LOGINS)) {
        failConnection(d, TextFiles.Kind.DOWN, config.downMotdMessage(), Reason.GAMEDOWN);
      } else {
        failConnection(d, TextFiles.Kind.FULL, config.fullMotdMessage(), Reason.GAMEFULL);
      }
    } else if (command.startsWith("cr")) {
      if (!db.isEnabled(ControlFlag.LOGINS)) {
        failConnection(d, TextFiles.Kind.DOWN, config.downMotdMessage(), Reason.GAMEDOWN);
        return;
      }
      if (max >= 0 && connectedCount() > max) {
        failConnection(d, TextFiles.Kind.FULL, config.fullMotdMessage(), Reason.GAMEFULL);
        return;
      }
      if ((d.hostInfo & SiteRule.REGISTRATION) != 0) {
        d.queueWrite(files.get(TextFiles.Kind.CREATE_REGISTER));
        return;
      }
      MushObject player = Players.create(db, line.user(), line.password(), false, message -> {});
      if (player == null) {
        GameLog.at(config, LogCategory.CREATE)
            .addKeyValue("name", line.user())
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("player creation refused");
        d.queueRaw(CREATE_FAIL);
      } else {
        GameLog.at(config, LogCategory.CREATE)
            .addKeyValue("player", GameLog.object(player))
            .addKeyValue("descriptor", d.number)
            .addKeyValue("address", d.address)
            .log("player created at login");
        processor.modules().playerCreated(processor.context(player), player, false);
        Locations.move(db, player, Players.startRoom(db));
        logIn(d, player, TextFiles.Kind.NEWUSER);
      }
    } else {
      welcome(d);
    }
  }

  /**
   * {@code failconn}: a refused login or creation sees the file ({@code down_file} or {@code
   * full_file}) and the one-line message, and is disconnected.
   */
  private void failConnection(Descriptor d, TextFiles.Kind file, String message, Reason reason) {
    GameLog.at(config, LogCategory.LOGINS)
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", d.address)
        .addKeyValue("reason", reason.name().toLowerCase(java.util.Locale.ROOT))
        .log("login refused");
    d.queueWrite(files.get(file));
    if (!message.isEmpty()) {
      d.queueRaw(message);
      d.queueRaw("\r\n");
    }
    shutdownSocket(d, reason);
  }

  /** {@code player} logs in on {@code d}: the given screens, then {@code announce_connect}. */
  private void logIn(Descriptor d, MushObject player, TextFiles.Kind... screens) {
    // a player in an @program is in it on the new connection too
    d.program = program(player);
    d.logIn(player, now());
    GameLog.at(config, LogCategory.LOGINS)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", d.address)
        .log("connected");
    for (TextFiles.Kind screen : screens) {
      d.queueWrite(files.get(screen));
    }
    announceConnect(player, d);
    if (d.program != null) {
      d.queueRaw(PROGRAM_PROMPT);
    }
  }

  /** {@code parse_connect}'s three words; all empty for a line that isn't one. */
  record ConnectLine(String command, String user, String password) {
    static final ConnectLine EMPTY = new ConnectLine("", "", "");
  }

  /** {@code parse_connect}: command, user (in quotes with player_name_spaces), password. */
  ConnectLine parseConnect(String msg) {
    if (msg.length() > MBUF_SIZE) {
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
   * record); its {@code Last} becomes now.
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
    Instant now = db.clock().instant();
    player.setAttribute(BuiltinAttributes.LAST, CTime.ctime(now, db.clock().getZone()));
    return player;
  }

  private int connectedCount() {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.isConnected()) {
        count++;
      }
    }
    return count;
  }

  private int connectionsOf(MushObject player) {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        count++;
      }
    }
    return count;
  }

  /** {@code announce_connect}. */
  private void announceConnect(MushObject player, Descriptor d) {
    d.timeout = timeoutFor(player);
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
    if (AttributeAccess.isWizard(db, player)) {
      if (!config.wizardMotdMessage().isEmpty()) {
        rawNotify(
            player,
            ansi
                ? HILITE + "WIZMOTD:" + Ansi.NORMAL + " " + config.wizardMotdMessage() + "\n"
                : "WIZMOTD: " + config.wizardMotdMessage() + "\n");
      }
      if (!db.isEnabled(ControlFlag.LOGINS)) {
        rawNotify(player, "*** Logins are disabled.");
      }
    }
    AttributeValue pageLock = player.getAttribute(BuiltinAttributes.LPAGE);
    if (pageLock != null && !pageLock.text().isEmpty()) {
      rawNotify(player, "Your PAGE LOCK is set.  You may be unable to receive some pages.");
    }
    player.removeFlag(Flag.VACATION);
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
      Queue.waitQue(ctx, obj, player, 0, null, null, action, args, CommandQueue.emptyRegisters());
    }
  }

  /** {@code do_dbck(NOTHING, NOTHING, 0)}: no one hears "Done.". */
  private void automaticDbck() {
    MushObject god = db.get(Database.GOD);
    if (god != null) {
      Destruction.dbck(processor.context(god), null);
    }
  }

  /**
   * {@code process_preload}'s startups: every object with {@code @startup} (HAS_STARTUP, not GOING)
   * runs it, caused by its owner, the queue run as they're added.
   */
  void runStartups() {
    for (int i = 0; i < db.top(); i++) {
      MushObject thing = db.get(i);
      if (thing == null || thing.hasFlag(Flag.GOING)) {
        continue;
      }
      queue.runTop(10);
      MushObject owner = db.get(thing.getOwner());
      if (thing.hasFlag(Flag.HAS_STARTUP) && owner != null) {
        Verbs.perform(
            processor.context(owner),
            owner,
            thing,
            null,
            null,
            null,
            null,
            BuiltinAttributes.STARTUP,
            List.of());
        db.queue().second(db, db.clock().instant().getEpochSecond());
        queue.runTop(10);
      }
      CronCommands.preloadDaily(db, thing);
    }
  }

  /** {@code announce_disconnect}. */
  private void announceDisconnect(Descriptor d, String reason) {
    MushObject player = d.player;
    if (player.hasFlag(Flag.SUSPECT)) {
      broadcast(Flag.WIZARD, "[Suspect] " + player.getName() + " has disconnected.");
    }
    if ((d.hostInfo & SiteRule.SUSPECT) != 0) {
      broadcast(
          Flag.WIZARD,
          "[Suspect site: " + d.address + "] " + player.getName() + " has disconnected.");
    }
    if (connectionsOf(player) < 2) {
      announce(player, player.getName() + " has disconnected.");
      processor.modules().disconnecting(processor.context(player), player);
      broadcast(Flag.WATCHER, "GAME: " + player.getName() + " has disconnected.");
      player.removeFlag(Flag.CONNECTED);
      player.removeFlag(Flag.HTML);
      processor.modules().disconnected(processor.context(player), player);
      connectActions(player, BuiltinAttributes.ADISCONNECT, List.of(reason));
      undoAutoDark(d);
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
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.isConnected() && d.player.hasFlag(flag)) {
        queueLine(d, message);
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
    if (reason == Reason.LOGOUT && (hostInfo(d) & SiteRule.FORBIDDEN) != 0) {
      reason = Reason.QUIT;
    }
    logClosing(d, reason);
    if (d.isConnected()) {
      if (reason != Reason.LOGOUT && reason != Reason.SOCKDIED) {
        d.queueWrite(files.get(TextFiles.Kind.QUIT));
      }
      announceDisconnect(d, reason.message);
      // the player's last connection takes its @program with it
      if (d.program != null && connectionsOf(d.player) < 2) {
        endProgram(d.player);
      }
      d.program = null;
    } else if (reason == Reason.LOGOUT) {
      reason = Reason.QUIT;
    }
    d.flush();
    if (reason == Reason.LOGOUT) {
      d.startLogin(now(), config.retryLimit(), config.commandQuotaMax());
      d.hostInfo = hostInfo(d);
      welcome(d);
      return;
    }
    d.closed = true;
    if (d.session != null && reason != Reason.SOCKDIED && d.sendClose()) {
      end(d.channel, d.key, d.session);
    } else {
      if (d.session != null && reason != Reason.SOCKDIED) {
        closedSessions.add(d.session);
      }
      if (d.channel != null) {
        closeQuietly(d.channel);
      }
    }
    d.clearQueues();
    descriptors.remove(d);
  }

  /** The log entries for a connection that ends or logs out. */
  private void logClosing(Descriptor d, Reason reason) {
    String why = reason.name().toLowerCase(java.util.Locale.ROOT);
    if (d.isConnected()) {
      MushObject player = d.player;
      GameLog.at(config, LogCategory.LOGINS)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("descriptor", d.number)
          .addKeyValue("reason", why)
          .log(reason == Reason.LOGOUT ? "logged out" : "disconnected");
      GameLog.at(config, LogCategory.ACCOUNTING)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("commands", d.commandCount)
          .addKeyValue("seconds", now() - d.connectedAt)
          .addKeyValue("location", GameLog.object(player.getLocation()))
          .addKeyValue("money", player.getPennies())
          .addKeyValue("address", d.address)
          .addKeyValue("reason", why)
          .log("session");
    }
    if (reason != Reason.LOGOUT) {
      GameLog.at(config, LogCategory.NETWORK)
          .addKeyValue("descriptor", d.number)
          .addKeyValue("address", d.address)
          .addKeyValue("reason", why)
          .log("connection closed");
    }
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
      if (d.player == player) {
        queueString(d, message);
      }
    }
  }

  private void rawNotify(MushObject player, String message) {
    if (message.isEmpty() || !player.hasFlag(Flag.CONNECTED)) {
      return;
    }
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        queueLine(d, message);
      }
    }
  }

  /**
   * {@code queue_string}: with {@code ansi_colors} on, a player without the ANSI flag gets the
   * codes stripped (a connection not logged in reads player #0, never ANSI). Not yet: NOBLEED's
   * {@code normal_to_white}.
   */
  /** {@link #queueString} and a CRLF. */
  void queueLine(Descriptor d, String text) {
    queueString(d, text);
    d.queueRaw("\r\n");
  }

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
