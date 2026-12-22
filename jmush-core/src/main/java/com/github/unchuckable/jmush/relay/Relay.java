package com.github.unchuckable.jmush.relay;

import com.sun.net.httpserver.HttpServer;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the players' connections in front of a server that may restart: every client gets a TCP
 * connection of its own to the server (see {@link Handshake} and {@link Frames}), so a slow client
 * only holds up itself. While there is no server, clients just wait -- what they type stays unread
 * -- and are connected again, under the same session key, when one answers. It knows nothing of
 * telnet or the game, and depends on nothing else in jmush.
 *
 * <p>One thread, in {@link #run}, which never blocks but to wait for events (host names are looked
 * up on another thread); {@link #stop} and {@link #disconnect} may come from any.
 */
public final class Relay {

  private static final Logger LOG = LoggerFactory.getLogger("jmush.relay");

  private static final long RETRY_MILLIS = 100;

  /** How long a client the server has closed may take to read what's left for it. */
  private static final long LINGER_MILLIS = 10_000;

  private static final int BUFFER = 16 * 1024;

  /** What a client hears when the relay already holds {@link #maxClients}. */
  public static final String FULL_MESSAGE = "The game is full. Please try again later.\r\n";

  /** What a client hears when too many already wait for a server that isn't there. */
  public static final String BUSY_MESSAGE =
      "The game is restarting. Please try again in a minute.\r\n";

  /** Refused clients are logged once in this time. */
  private static final long REFUSAL_LOG_MILLIS = 60_000;

  /** What a client hears once it has waited {@link #noticeMillis} for a server. */
  public static final String WAITING_MESSAGE =
      "The game is restarting. Please stay connected: you will be let in when it is back.\r\n";

  /** Where a session's connection to the server stands. */
  private enum Link {
    NONE,
    CONNECTING,
    /** Waiting for the server's nonce. */
    GREETING,
    /** Waiting for the server's proof. */
    PROVING,
    OPEN,
    /** The server knows that the client has gone; waiting for it to close. */
    TOLD
  }

  private static final class Session {
    final String key;
    final String address;
    final SocketChannel client;
    final SelectionKey clientKey;

    /**
     * From the client, for the server: {@link #sent} bytes the server may not have yet, then those
     * still to send. {@link #upAcked} bytes of the session came before.
     */
    final ByteBuffer up = ByteBuffer.allocate(BUFFER);

    int sent;
    long upAcked;

    /** From the server, for the client (in write mode); how much so far, and what it was told. */
    final ByteBuffer down = ByteBuffer.allocate(BUFFER);

    long received;
    long receivedTold;

    Link link = Link.NONE;
    SocketChannel server;
    SelectionKey serverKey;
    long linkSince;
    long lastHeard;
    long lastSent;

    /** The handshake's line being read, and our nonce. */
    final StringBuilder line = new StringBuilder();

    String serverNonce;
    String nonce;

    /** To the server: what must go out next, then so many unsent bytes of {@link #up}. */
    ByteBuffer out = ByteBuffer.allocate(0);

    int outData;
    boolean closing;

    /** From the server: its frames, taken apart ({@link ServerFrames}). */
    Frames.Reader frames;

    /** The client has gone; the server must hear of it. */
    boolean gone;

    /** The server has closed the session: only {@link #down} is left to deliver. */
    boolean ended;

    /** Since when the session has had no open connection to the server. */
    long unlinkedSince = Frames.millis();

    /** Whether it has been told about this wait ({@link #WAITING_MESSAGE}). */
    boolean noticed;

    long endedSince;

    Session(String key, String address, SocketChannel client, SelectionKey clientKey) {
      this.key = key;
      this.address = address;
      this.client = client;
      this.clientKey = clientKey;
    }
  }

  private final Endpoint serverEndpoint;
  private final byte[] secret;
  private final String prefix = Handshake.nonce();
  private final List<Session> sessions = new ArrayList<>();
  private final ByteBuffer buffer = ByteBuffer.allocate(BUFFER);
  private final Selector selector;
  private final ServerSocketChannel listener;
  private final SelectionKey listenerKey;
  private final Acceptor acceptor;
  private final CountDownLatch ended = new CountDownLatch(1);
  private final AtomicBoolean resolving = new AtomicBoolean();

  /** Work for the relay's thread, from others ({@link HealthCheck}). */
  private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();

  private volatile HttpServer health;
  private volatile InetSocketAddress serverAddress;
  private long heartbeat = Frames.HEARTBEAT_MILLIS;
  private long silence = Frames.SILENCE_MILLIS;
  private int maxClients = 4096;
  private int maxWaiting = 1024;
  private String fullMessage = FULL_MESSAGE;
  private String busyMessage = BUSY_MESSAGE;
  private String waitingMessage = WAITING_MESSAGE;
  private long noticeMillis = 3000;
  private long lastRefusal = Frames.millis() - REFUSAL_LOG_MILLIS;
  private int refusedSince;
  private long lastNumber;

  /** The last attempt succeeded; until then one session at a time tries. */
  private boolean serverUp;

  private long nextTry = Frames.millis();
  private String lastProblem = "";
  private volatile boolean stopping;
  private volatile boolean leaving;
  private long leavingSince;

  /** Listens on {@code address} for clients of the server at {@code server}. */
  public Relay(SocketAddress address, Endpoint server, byte[] secret) throws IOException {
    this.serverEndpoint = server;
    this.secret = secret.clone();
    selector = Selector.open();
    listener = ServerSocketChannel.open();
    listener.setOption(StandardSocketOptions.SO_REUSEADDR, true);
    listener.bind(address);
    listener.configureBlocking(false);
    listenerKey = listener.register(selector, SelectionKey.OP_ACCEPT);
    acceptor =
        new Acceptor(
            listener,
            listenerKey,
            e -> LOG.atError().setCause(e).log("can't accept connections, trying again"));
    resolve();
  }

  /** Changes when pings are sent and silence is noticed; for tests, before {@link #run}. */
  public Relay heartbeat(long everyMillis, long silenceMillis) {
    heartbeat = everyMillis;
    silence = silenceMillis;
    return this;
  }

  /**
   * At most {@code clients} clients, and while no server answers at most {@code waiting} of them
   * waiting for one; past either, a new client is told so ({@link #messages}) and closed. Before
   * {@link #run}.
   */
  public Relay limits(int clients, int waiting) {
    maxClients = clients;
    maxWaiting = waiting;
    return this;
  }

  /**
   * What clients hear from the relay itself: turned away because there are too many ({@code full})
   * or too many waiting ({@code busy}), and once per wait for a server, after {@link #noticeAfter}
   * ({@code waiting}; empty: nothing). Before {@link #run}.
   */
  public Relay messages(String full, String busy, String waiting) {
    fullMessage = full;
    busyMessage = busy;
    waitingMessage = waiting;
    return this;
  }

  /** How long a client waits for a server before it hears the waiting message. */
  public Relay noticeAfter(long millis) {
    noticeMillis = millis;
    return this;
  }

  public int port() throws IOException {
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  /**
   * Answers {@code GET /health} on {@code address} while {@link #run}'s loop runs (see {@link
   * HealthCheck}); returns the port. It stops with the loop.
   */
  public int health(InetSocketAddress address) throws IOException {
    health = HealthCheck.serve(address, this::execute);
    return health.getAddress().getPort();
  }

  /** Runs {@code task} on the relay's thread, in its next round. */
  private void execute(Runnable task) {
    tasks.add(task);
    selector.wakeup();
  }

  /**
   * Ends {@link #run} after the server has ended: what it still sent is delivered, clients it
   * hasn't closed are dropped.
   */
  public void stop() {
    stopping = true;
    selector.wakeup();
  }

  /** Drops every client, telling the server, and waits up to {@code millis} for {@link #run}. */
  public void disconnect(long millis) throws InterruptedException {
    leaving = true;
    stopping = true;
    selector.wakeup();
    ended.await(millis, TimeUnit.MILLISECONDS);
  }

  public void run() throws IOException {
    try {
      while (true) {
        long now = Frames.millis();
        if (stopping) {
          wind(now);
          if (sessions.isEmpty()) {
            break;
          }
        }
        for (Runnable task; (task = tasks.poll()) != null; ) {
          task.run();
        }
        connectServer(now);
        selector.select(acceptor.resume(prepare(now)));
        Set<SelectionKey> ready = selector.selectedKeys();
        if (ready.contains(listenerKey) && listenerKey.isValid()) {
          accept();
        }
        now = Frames.millis();
        for (Session s : List.copyOf(sessions)) {
          serve(s, ready, now);
        }
        ready.clear();
      }
    } finally {
      HttpServer server = health;
      if (server != null) {
        server.stop(0);
      }
      for (Session s : List.copyOf(sessions)) {
        remove(s);
      }
      listener.close();
      selector.close();
      ended.countDown();
    }
  }

  /** On the way out: nobody new, and nobody who'd have to wait for a server. */
  private void wind(long now) throws IOException {
    listener.close();
    if (leaving && leavingSince == 0) {
      leavingSince = now;
      for (Session s : sessions) {
        clientGone(s);
      }
    }
    for (Session s : List.copyOf(sessions)) {
      boolean noServer = s.link != Link.OPEN && s.link != Link.TOLD;
      if ((noServer && !s.ended) || (leaving && now - leavingSince > LINGER_MILLIS)) {
        remove(s);
      }
    }
  }

  private void accept() {
    SocketChannel client = acceptor.accept();
    if (client == null) {
      return;
    }
    try {
      client.configureBlocking(false);
      client.setOption(StandardSocketOptions.TCP_NODELAY, true);
      client.setOption(StandardSocketOptions.SO_SNDBUF, Frames.SOCKET_BUFFER);
      String address =
          ((InetSocketAddress) client.getRemoteAddress()).getAddress().getHostAddress();
      boolean full = sessions.size() >= maxClients;
      if (full || (!serverUp && waiting() >= maxWaiting)) {
        refuse(client, address, full ? fullMessage : busyMessage);
        return;
      }
      SelectionKey key = client.register(selector, 0);
      Session s = new Session(prefix + "-" + ++lastNumber, address, client, key);
      s.frames = new ServerFrames(s);
      sessions.add(s);
    } catch (IOException e) {
      close(client);
    }
  }

  /** Turns a client away with {@code message}; logged once a minute, with the count since. */
  private void refuse(SocketChannel client, String address, String message) throws IOException {
    refusedSince++;
    long now = Frames.millis();
    if (now - lastRefusal >= REFUSAL_LOG_MILLIS) {
      LOG.atWarn()
          .addKeyValue("address", address)
          .addKeyValue("clients", sessions.size())
          .addKeyValue("refused", refusedSince)
          .log("turning clients away: too many");
      lastRefusal = now;
      refusedSince = 0;
    }
    // a new socket has room for a line; what doesn't fit is lost
    client.write(ByteBuffer.wrap(message.getBytes(StandardCharsets.ISO_8859_1)));
    client.close();
  }

  // --- the connection to the server ------------------------------------------------------------

  /** Looks the server's address up, on another thread: it may take its time. */
  private void resolve() {
    if (!resolving.compareAndSet(false, true)) {
      return;
    }
    Thread thread =
        new Thread(
            () -> {
              InetSocketAddress found =
                  new InetSocketAddress(serverEndpoint.host(), serverEndpoint.port());
              serverAddress = found.isUnresolved() ? null : found;
              resolving.set(false);
              selector.wakeup();
            },
            "relay-resolver");
    thread.setDaemon(true);
    thread.start();
  }

  /** Connects the sessions without a server: all of them, or one to see whether it's there. */
  private void connectServer(long now) {
    if (stopping || now - nextTry < 0) {
      return;
    }
    if (!serverUp
        && sessions.stream()
            .anyMatch(
                s ->
                    s.link == Link.CONNECTING
                        || s.link == Link.GREETING
                        || s.link == Link.PROVING)) {
      return;
    }
    InetSocketAddress address = serverAddress;
    for (Session s : List.copyOf(sessions)) {
      if (s.link != Link.NONE || s.ended) {
        continue;
      }
      if (address == null) {
        linkFailed("can't find " + serverEndpoint.host(), now);
        return;
      }
      s.linkSince = now;
      try {
        s.server = SocketChannel.open();
        s.server.configureBlocking(false);
        s.server.setOption(StandardSocketOptions.TCP_NODELAY, true);
        s.server.setOption(StandardSocketOptions.SO_RCVBUF, Frames.SOCKET_BUFFER);
        s.link = s.server.connect(address) ? Link.GREETING : Link.CONNECTING;
        s.serverKey = s.server.register(selector, 0);
      } catch (IOException e) {
        dropServer(s, String.valueOf(e.getMessage()), now);
        return;
      }
      if (!serverUp) {
        return;
      }
    }
  }

  private void linkFailed(String problem, long now) {
    serverUp = false;
    nextTry = now + RETRY_MILLIS;
    if (!problem.equals(lastProblem)) {
      lastProblem = problem;
      LOG.atWarn()
          .addKeyValue("server", serverEndpoint)
          .addKeyValue("problem", problem)
          .log("no server");
    }
    resolve();
  }

  /** Reads the handshake, no further than it goes. */
  private void greet(Session s, long now) throws IOException {
    while (s.link == Link.GREETING || s.link == Link.PROVING) {
      try {
        if (!Handshake.readLine(s.server, s.line)) {
          return;
        }
      } catch (EOFException e) {
        throw new IOException(
            s.link == Link.PROVING
                ? "it refused the connection (the same secret on both sides?)"
                : "it closed the connection");
      }
      String[] words = s.line.toString().split(" ");
      s.line.setLength(0);
      if (!words[0].equals(Handshake.VERSION)
          || words.length != (s.link == Link.GREETING ? 2 : 3)) {
        throw new IOException("not a jmush server of this version");
      }
      if (s.link == Link.GREETING) {
        s.serverNonce = words[1];
        s.nonce = Handshake.nonce();
        String received = Long.toString(s.received);
        String proof =
            Handshake.relayProof(secret, s.serverNonce, s.nonce, s.key, s.address, received);
        s.out =
            ByteBuffer.wrap(
                String.join(
                        " ", Handshake.VERSION, s.nonce, s.key, s.address, received, proof + "\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        s.link = Link.PROVING;
      } else {
        if (!Handshake.matches(
            Handshake.serverProof(secret, s.serverNonce, s.nonce, s.key, words[1]), words[2])) {
          throw new IOException("it doesn't know the secret");
        }
        resume(s, Handshake.count(words[1]));
        s.link = Link.OPEN;
        s.noticed = false;
        s.lastHeard = now;
        s.lastSent = now;
        if (!serverUp) {
          serverUp = true;
          lastProblem = "";
          LOG.atInfo().addKeyValue("server", serverEndpoint).log("connected to the server");
        }
      }
    }
  }

  /** Goes on where the server says it is. */
  private static void resume(Session s, long serverReceived) {
    if (serverReceived == Handshake.NEW_SESSION) {
      // a new client, or the server has crashed: what it had been sent is gone with it
      discard(s, s.sent);
      s.upAcked = 0;
      s.received = 0;
    } else {
      discard(s, (int) Math.clamp(serverReceived - s.upAcked, 0, s.up.position()));
      s.upAcked = serverReceived;
    }
    s.sent = 0;
    s.receivedTold = s.received;
  }

  /** The server has so many bytes more. */
  private static void discard(Session s, int bytes) {
    s.up.flip().position(bytes);
    s.up.compact();
  }

  // --- the loop --------------------------------------------------------------------------------

  /** Sets what each session waits for; returns the longest wait (0: no limit). */
  private long prepare(long now) {
    long timeout = 0;
    for (Session s : List.copyOf(sessions)) {
      if (s.ended && (s.down.position() == 0 || now - s.endedSince > LINGER_MILLIS)) {
        remove(s);
        continue;
      }
      notice(s, now);
      if (!s.gone) {
        boolean read = s.link == Link.OPEN && s.up.hasRemaining();
        s.clientKey.interestOps(
            (read ? SelectionKey.OP_READ : 0)
                | (s.down.position() > 0 ? SelectionKey.OP_WRITE : 0));
      }
      switch (s.link) {
        case NONE -> {}
        case CONNECTING -> s.serverKey.interestOps(SelectionKey.OP_CONNECT);
        case GREETING, PROVING ->
            s.serverKey.interestOps(
                SelectionKey.OP_READ | (s.out.hasRemaining() ? SelectionKey.OP_WRITE : 0));
        case OPEN, TOLD -> {
          nextFrame(s, now);
          s.serverKey.interestOps(
              (s.down.hasRemaining() ? SelectionKey.OP_READ : 0)
                  | (s.out.hasRemaining() || s.outData > 0 ? SelectionKey.OP_WRITE : 0));
        }
      }
      timeout = s.link == Link.NONE && !s.ended ? RETRY_MILLIS : timeout == 0 ? 1000 : timeout;
    }
    return sessions.isEmpty() ? 0 : Math.min(timeout, Math.max(50, heartbeat));
  }

  /** Starts the next frame for the server, if the last is out and there's something to say. */
  private void nextFrame(Session s, long now) {
    if (s.link != Link.OPEN || s.closing || s.out.hasRemaining() || s.outData > 0) {
      return;
    }
    int unsent = s.up.position() - s.sent;
    if (unsent > 0) {
      s.outData = unsent;
      s.out = Frames.header(Frames.DATA, unsent);
    } else if (s.gone) {
      s.closing = true;
      s.out = Frames.close();
    } else if (s.received - s.receivedTold >= Frames.ACK_BYTES || now - s.lastSent >= heartbeat) {
      s.receivedTold = s.received;
      s.out = Frames.ping(s.received);
    }
  }

  private void serve(Session s, Set<SelectionKey> ready, long now) {
    if (s.link != Link.NONE && ready.contains(s.serverKey)) {
      try {
        serveServer(s, now);
      } catch (IOException e) {
        dropServer(s, String.valueOf(e.getMessage()), now);
      }
    }
    checkSilence(s, now);
    if (s.gone || !s.clientKey.isValid() || !ready.contains(s.clientKey)) {
      return;
    }
    try {
      if (s.clientKey.isWritable()) {
        s.down.flip();
        try {
          s.client.write(s.down);
        } finally {
          s.down.compact();
        }
      }
      if (s.clientKey.isReadable() && s.client.read(s.up) < 0) {
        clientGone(s);
      }
    } catch (IOException e) {
      clientGone(s);
    }
  }

  private void checkSilence(Session s, long now) {
    switch (s.link) {
      case NONE -> {}
      case CONNECTING, GREETING, PROVING -> {
        if (now - s.linkSince > Frames.HANDSHAKE_MILLIS) {
          dropServer(s, "no answer", now);
        }
      }
      case OPEN, TOLD -> {
        if ((s.serverKey.interestOps() & SelectionKey.OP_READ) == 0) {
          s.lastHeard = now; // we aren't listening: the client is slow
        } else if (now - s.lastHeard > silence) {
          dropServer(s, "silence", now);
        }
      }
    }
  }

  private void serveServer(Session s, long now) throws IOException {
    if (s.link == Link.CONNECTING) {
      if (s.server.finishConnect()) {
        s.link = Link.GREETING;
      }
      return;
    }
    if (s.serverKey.isReadable()) {
      if (s.link == Link.GREETING || s.link == Link.PROVING) {
        greet(s, now);
      } else if (!readServer(s, now)) {
        if (!s.ended) {
          dropServer(s, "", now);
        }
        return;
      }
    }
    if (s.serverKey.isWritable()) {
      writeServer(s, now);
    }
  }

  private void writeServer(Session s, long now) throws IOException {
    if (s.out.hasRemaining()) {
      s.server.write(s.out);
      s.lastSent = now;
      if (s.out.hasRemaining()) {
        return;
      }
      if (s.closing) {
        s.link = Link.TOLD;
        s.server.shutdownOutput();
        return;
      }
    }
    if (s.outData > 0) {
      ByteBuffer next = s.up.duplicate().limit(s.sent + s.outData).position(s.sent);
      int written = s.server.write(next);
      s.sent += written;
      s.outData -= written;
      s.lastSent = now;
    }
  }

  /** Reads no more than the client's buffer holds, and takes the frames apart; false at the end. */
  private boolean readServer(Session s, long now) throws IOException {
    buffer.clear().limit(s.down.remaining());
    if (s.server.read(buffer) < 0) {
      return false;
    }
    s.lastHeard = now;
    buffer.flip();
    if (s.frames.read(buffer)) {
      s.ended = true;
      s.endedSince = now;
      closeServer(s);
      return false;
    }
    return true;
  }

  /** A session's frames from the server: the client's bytes go down, the counts free {@code up}. */
  private final class ServerFrames extends Frames.Reader {
    private final Session s;

    ServerFrames(Session s) {
      this.s = s;
    }

    @Override
    protected void data(ByteBuffer part) {
      s.received += part.remaining();
      if (!s.gone) {
        s.down.put(part);
      }
    }

    @Override
    protected void ping(long count) {
      int acked = (int) Math.clamp(count - s.upAcked, 0, s.sent);
      discard(s, acked);
      s.sent -= acked;
      s.upAcked += acked;
    }
  }

  // --- endings ---------------------------------------------------------------------------------

  private void clientGone(Session s) {
    s.gone = true;
    s.down.clear();
    close(s.client);
  }

  private void closeServer(Session s) {
    if (s.link == Link.OPEN || s.link == Link.TOLD) {
      s.unlinkedSince = Frames.millis(); // failed attempts don't start the wait again
    }
    close(s.server);
    s.server = null;
    s.serverKey = null;
    s.link = Link.NONE;
    s.line.setLength(0);
    s.out = ByteBuffer.allocate(0);
    // up keeps what the server may not have got
    s.outData = 0;
    s.closing = false;
    s.frames.reset();
  }

  /** The clients waiting for a server. */
  private int waiting() {
    int count = 0;
    for (Session s : sessions) {
      if (s.link != Link.OPEN && s.link != Link.TOLD && !s.ended) {
        count++;
      }
    }
    return count;
  }

  /**
   * Tells a client that has waited long enough why nothing happens, once per wait: on a line of its
   * own if the game had said something already, and only if there's room.
   */
  private void notice(Session s, long now) {
    if (s.noticed
        || s.ended
        || s.gone
        || s.link == Link.OPEN
        || s.link == Link.TOLD
        || waitingMessage.isEmpty()
        || now - s.unlinkedSince < noticeMillis) {
      return;
    }
    s.noticed = true;
    byte[] text =
        ((s.received > 0 ? "\r\n" : "") + waitingMessage).getBytes(StandardCharsets.ISO_8859_1);
    if (s.down.remaining() >= text.length) {
      s.down.put(text);
    }
  }

  /** The connection to the server is over, the session isn't. */
  private void dropServer(Session s, String problem, long now) {
    Link was = s.link;
    closeServer(s);
    if (was == Link.TOLD) {
      remove(s);
    } else if (was != Link.OPEN) {
      linkFailed(problem, now);
    }
  }

  private void remove(Session s) {
    close(s.server);
    close(s.client);
    sessions.remove(s);
  }

  private static void close(SocketChannel channel) {
    if (channel != null) {
      try {
        channel.close();
      } catch (IOException e) {
        // gone already
      }
    }
  }
}
