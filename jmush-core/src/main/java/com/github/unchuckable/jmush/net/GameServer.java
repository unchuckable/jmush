package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.AbortedException;
import com.github.unchuckable.jmush.command.AccessDirectives;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CronCommands;
import com.github.unchuckable.jmush.command.Destruction;
import com.github.unchuckable.jmush.command.DumpCommands;
import com.github.unchuckable.jmush.command.QueueRunner;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.SiteRule;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CTime;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.Verbs;
import com.github.unchuckable.jmush.mushcode.functions.builtin.InfoFunctions;
import com.github.unchuckable.jmush.relay.Acceptor;
import com.github.unchuckable.jmush.relay.Frames;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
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
 * <p>The relay's side lives in {@link RelaySessions}, logging in and the connect/disconnect
 * announcements in {@link Logins}.
 *
 * <p>Not yet: hostname lookups.
 */
public final class GameServer implements Executor, Connections {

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

  private final Database db;
  private final MushConfig config;
  private final CommandProcessor processor;
  private final TextFiles files;
  private final WhoList who;

  /** {@code descriptor_list}: newest first, as C links new descriptors in front. */
  private final List<Descriptor> descriptors = new ArrayList<>();

  /** The relay's connections and sessions. */
  final RelaySessions relay = new RelaySessions(this);

  private final Logins logins;

  private final ByteBuffer readBuffer = ByteBuffer.allocate(8000);
  private Selector selector;
  private ServerSocketChannel listener;
  private SelectionKey listenerKey;
  private Acceptor acceptor;

  /** Work for the game thread from other threads ({@link #execute}). */
  private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();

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
    this.logins = new Logins(this, processor, files);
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
    acceptor = new Acceptor(listener, listenerKey, this::acceptFailed);
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  /** Logs that a listener can't accept connections (no file descriptors left, say). */
  void acceptFailed(IOException e) {
    GameLog.at(config, LogCategory.PROBLEMS, Level.ERROR)
        .setCause(e)
        .log("can't accept connections, trying again");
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
    return relay.bind(selector, address, secret);
  }

  /** Takes over {@code state}'s sessions ({@code load_restart_db}). Call it before {@link #run}. */
  public void restore(RestartState state) {
    restored = state;
    db.setStartTimes(
        Instant.ofEpochSecond(state.startTime()), db.clock().instant(), state.restarts() + 1);
    db.setDoingHeader(state.doingHeader());
    recordPlayers = state.recordPlayers();
    for (Descriptor d : relay.restore(state)) {
      descriptors.add(d);
      nextNumber = Math.max(nextNumber, d.number + 1);
    }
    state.markConnected(db);
  }

  /** After {@link #run}: what the next server gets if this one ended for {@code @restart}. */
  public Optional<RestartState> handedOver() {
    return Optional.ofNullable(handedOver);
  }

  @Override
  public boolean canRestart() {
    return relay.isListening();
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

  /**
   * Runs {@code task} on the game thread, in the loop's next round (soon: it wakes the loop); a
   * task given when the loop doesn't run never runs. Callable from any thread.
   */
  @Override
  public boolean spendQuota(MushObject player) {
    for (Descriptor d : descriptors) {
      if (d.player == player && d.quota > 0) {
        d.quota--;
        return true;
      }
    }
    return false;
  }

  @Override
  public void execute(Runnable task) {
    tasks.add(task);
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
      failed(e);
      throw e;
    } finally {
      closeDown(failure);
    }
  }

  /**
   * C's {@code sighandler} for a fatal signal: whatever was running may have left the database half
   * changed, so nothing of it is kept. With {@code signal_action default} and a relay the sessions
   * go to the next server, which starts from the last checkpoint ({@code Main} doesn't dump);
   * otherwise everyone is disconnected, as after {@code @shutdown/abort}.
   */
  private void failed(Throwable failure) {
    if (!(failure instanceof AbortedException) && canRestart() && !config.signalActionExit()) {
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
      for (Runnable task; (task = tasks.poll()) != null; ) {
        task.run();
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
          d.lastHeard = Frames.millis(); // we aren't listening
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
        // one still being written puts the next off
        if (db.isEnabled(ControlFlag.CHECKPOINTING)
            && dumpCounter <= now
            && !db.dumps().running()) {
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
      if (acceptor != null) {
        acceptor.resume(timeout); // timeout is short enough
      }
      relay.resumeAccepting();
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
      relay.ready(selector, ready);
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
        } else if ((key.isReadable() && !relay.read(d)) || (key.isWritable() && !d.flush())) {
          RelaySessions.detach(d);
        }
      }
      // after reading: what came while this thread was busy isn't silence
      if (tick) {
        relay.check();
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
    // first, so the relay waits for the next server instead of coming back to this one
    attempt(problems, relay::closeListener);
    // close_sockets(0, "Going down - Bye")
    for (Descriptor d : List.copyOf(descriptors)) {
      if (!restarting || d.session == null) {
        attempt(
            problems,
            () -> {
              if (!(failure instanceof AbortedException)) {
                queueLine(d, "Going down - Bye");
              }
              if (failure == null) {
                shutdownSocket(d, Reason.GOING_DOWN);
              } else {
                closeAfterFailure(d);
              }
            });
      }
    }
    attempt(problems, () -> handedOver = relay.handOver(selector, restarting));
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
    boolean closeSent = false;
    if (d.session != null) {
      closeSent = d.sendClose();
      relay.end(d, closeSent);
    }
    if (!closeSent && d.channel != null) {
      closeQuietly(d.channel);
    }
    d.clearQueues();
    descriptors.remove(d);
  }

  private void broadcastAll(String message) {
    for (Descriptor d : List.copyOf(descriptors)) {
      if (d.isConnected()) {
        queueLine(d, message);
        d.flush();
      }
    }
  }

  static void closeQuietly(SocketChannel channel) {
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
        if (d.closed || (d.quota <= 0 && d.capture == null) || d.input.isEmpty()) {
          continue;
        }
        processed++;
        if (d.capture != null) {
          // collected, not run: no quota
          d.lastTime = now();
          String told = d.capture.line(d.nextLine());
          if (told != null) {
            d.capture = null;
            queueLine(d, told);
          }
          continue;
        }
        String line = Descriptor.printable(d.nextLine());
        if (line.isEmpty()) {
          continue;
        }
        d.quota--;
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

  private void accept() {
    SocketChannel channel = acceptor.accept();
    if (channel == null) {
      return;
    }
    InetAddress inetAddress;
    String address;
    SelectionKey key;
    try {
      channel.configureBlocking(false);
      SocketAddress remote = channel.getRemoteAddress();
      inetAddress = remote instanceof InetSocketAddress inet ? inet.getAddress() : null;
      address = inetAddress != null ? inetAddress.getHostAddress() : String.valueOf(remote);
      key = channel.register(selector, SelectionKey.OP_READ);
    } catch (IOException e) {
      closeQuietly(channel); // gone already
      return;
    }
    connect(channel, key, null, inetAddress, address);
  }

  /** {@code new_connection}: a client on {@code channel}, its own or the relay's for it. */
  void connect(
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
        byte[] file = files.get(TextFile.BADSITE);
        ByteBuffer badsite = session == null ? ByteBuffer.wrap(file) : Frames.data(file);
        for (int tries = 0; badsite.hasRemaining() && tries < 100; tries++) {
          if (channel.write(badsite) < 0) {
            break;
          }
        }
        if (session != null) {
          channel.write(Frames.close());
          relay.end(channel, key, session);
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
    d.attach(channel, key, Frames.millis());
    descriptors.add(0, d);
    GameLog.at(config, LogCategory.NETWORK)
        .addKeyValue("descriptor", d.number)
        .addKeyValue("address", address)
        .addKeyValue("relayed", session != null)
        .log("connection opened");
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

  /** The connection whose typed command is running, or null. */
  private Descriptor typing;

  private long typingSlot;

  // --- commands --------------------------------------------------------------------------------

  /** {@code handle_prog}'s prompt, ended by telnet's GOAHEAD. */
  static final String PROGRAM_PROMPT = "> \377\371";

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
      Queue.add(
          processor.context(programmer),
          programmer,
          player,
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
        d.isConnected() ? null : AccessDirectives.loggedOutCommand(db, command.substring(0, space));
    if (loggedOut == null && !d.isConnected()) {
      logins.checkConnect(d, command);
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
      typing = d;
      typingSlot = db.queue().slot() + 1; // what typed() begins
      try {
        processor.typed(d.player, command);
      } finally {
        typing = null;
      }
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
  public boolean isTyping(MushObject player) {
    // not a queue entry run from inside the typed command, as @kick does
    return typing != null && typing.player == player && db.queue().slot() == typingSlot;
  }

  @Override
  public boolean capture(MushObject player, LineCapture capture) {
    if (!isTyping(player)) {
      return false;
    }
    typing.capture = capture;
    return true;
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
  int timeoutFor(MushObject player) {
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

  static void undoAutoDark(Descriptor d) {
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
    for (Descriptor d : descriptors) {
      if (d.player == player && !d.closed) {
        d.queueWrite(files.get(file));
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
        d.queueWrite(files.get(TextFile.HTMLCONN));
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
  void welcome(Descriptor d) {
    d.queueRaw(PUEBLO_SUPPORT_MSG);
    boolean registration = (d.hostInfo & SiteRule.REGISTRATION) != 0;
    d.queueWrite(files.get(registration ? TextFile.REGISTER : TextFile.CONNECT));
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

  int connectedCount() {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.isConnected()) {
        count++;
      }
    }
    return count;
  }

  int connectionsOf(MushObject player) {
    int count = 0;
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        count++;
      }
    }
    return count;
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
        Verbs.didIt(processor.context(owner), owner, thing)
            .action(BuiltinAttributes.STARTUP)
            .perform();
        db.queue().second(db, db.clock().instant().getEpochSecond());
        queue.runTop(10);
      }
      CronCommands.preloadDaily(db, thing);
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
        d.queueWrite(files.get(TextFile.QUIT));
      }
      logins.announceDisconnect(d, reason.message);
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
    boolean closeSent = false;
    if (d.session != null && reason != Reason.SOCKDIED) {
      closeSent = d.sendClose();
      relay.end(d, closeSent);
    }
    if (!closeSent && d.channel != null) {
      closeQuietly(d.channel);
    }
    d.clearQueues();
    descriptors.remove(d);
  }

  /** The log entries for a connection that ends or logs out. */
  private void logClosing(Descriptor d, Reason reason) {
    String why = reason.name().toLowerCase(Locale.ROOT);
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

  void rawNotify(MushObject player, String message) {
    if (message.isEmpty() || !player.hasFlag(Flag.CONNECTED)) {
      return;
    }
    for (Descriptor d : descriptors) {
      if (d.player == player) {
        queueLine(d, message);
      }
    }
  }

  /** {@link #queueString} and a CRLF. */
  void queueLine(Descriptor d, String text) {
    queueString(d, text);
    d.queueRaw("\r\n");
  }

  /**
   * {@code queue_string}: with {@code ansi_colors} on, a player without the ANSI flag gets the
   * codes stripped (a connection not logged in reads player #0, never ANSI), one with NOBLEED white
   * after every return to normal. With {@code fix_ansi} on, {@code ansi()}'s ends are sent as
   * resets.
   */
  void queueString(Descriptor d, String text) {
    String out = text;
    if (config.ansiColors() && text.indexOf('\033') >= 0) {
      if (d.player == null || !d.player.hasFlag(Flag.ANSI)) {
        out = Ansi.strip(text);
      } else {
        if (config.fixAnsi()) {
          out = Ansi.endsToNormal(out);
        }
        if (d.player.hasFlag(Flag.NOBLEED)) {
          out = Ansi.normalToWhite(out);
        }
      }
    }
    d.queueWrite(out.getBytes(db.text().charset()));
  }
}
