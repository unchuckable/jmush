package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.relay.Acceptor;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.event.Level;

/**
 * The {@link GameServer}'s side of the {@code relay.Relay} (see DESIGN.md's relay decision): the
 * listening socket, relay connections in the {@link Handshake} and after our CLOSE, the sessions
 * known to be over, the timers that keep connections alive or give up on them, and the sessions'
 * hand-over to the next server ({@code dump_restart_db}/{@code load_restart_db}). The descriptors
 * themselves stay the server's.
 */
final class RelaySessions {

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
    final long since = Frames.millis();
    final StringBuilder line = new StringBuilder();

    Arrival(SocketChannel channel, SelectionKey key) {
      this.channel = channel;
      this.key = key;
    }
  }

  /** A relay connection after our CLOSE, until the relay closes it too. */
  private record Ending(SocketChannel channel, SelectionKey key, String session, long since) {}

  private final GameServer server;
  private final ByteBuffer readBuffer = ByteBuffer.allocate(8000);
  private byte[] secret;
  private ServerSocketChannel listener;
  private SelectionKey listenerKey;
  private Acceptor acceptor;
  private final List<Arrival> arrivals = new ArrayList<>();
  private final List<Ending> endings = new ArrayList<>();
  private long lastRefusal = Frames.millis() - REFUSAL_LOG_MILLIS;

  /** Sessions that are over, until the relay is known to have heard. */
  private final Set<String> closedSessions = new HashSet<>();

  /** How long a session waits for the relay, after a restart or a lost connection. */
  long sessionWait = 60_000;

  long heartbeat = Frames.HEARTBEAT_MILLIS;
  long silence = Frames.SILENCE_MILLIS;

  RelaySessions(GameServer server) {
    this.server = server;
  }

  /** Listens on {@code address} for a relay that knows {@code secret}; returns the port. */
  int bind(Selector selector, SocketAddress address, byte[] secret) throws IOException {
    this.secret = secret.clone();
    listener = ServerSocketChannel.open();
    listener.bind(address, RELAY_BACKLOG);
    listener.configureBlocking(false);
    listenerKey = listener.register(selector, SelectionKey.OP_ACCEPT);
    acceptor = new Acceptor(listener, listenerKey, server::acceptFailed);
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  /** Whether a relay can connect: what {@code @restart} needs. */
  boolean isListening() {
    return listener != null;
  }

  /** New relay connections, handshake lines and endings among the {@code ready} keys. */
  void ready(Selector selector, Set<SelectionKey> ready) throws IOException {
    if (listenerKey != null && ready.contains(listenerKey)) {
      accept(selector);
    }
    for (Arrival arrival : List.copyOf(arrivals)) {
      if (ready.contains(arrival.key)) {
        greet(arrival);
      }
    }
    readEndings(ready);
  }

  /** The first step of closing down: the relay waits for the next server from now on. */
  void closeListener() throws IOException {
    if (listener != null) {
      try {
        listener.close();
      } finally {
        for (Arrival arrival : arrivals) {
          GameServer.closeQuietly(arrival.channel);
        }
      }
    }
  }

  /** Before every {@code select}: listens again some time after accepting has failed. */
  void resumeAccepting() {
    if (acceptor != null) {
      acceptor.resume(0);
    }
  }

  private void accept(Selector selector) {
    for (SocketChannel channel = acceptor.accept(); channel != null; channel = acceptor.accept()) {
      if (arrivals.size() >= MAX_ARRIVALS) {
        GameServer.closeQuietly(channel);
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
        GameServer.closeQuietly(channel);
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
    try {
      if (Handshake.readLine(arrival.channel, arrival.line)) {
        arrivals.remove(arrival);
        welcome(arrival);
      }
    } catch (IOException e) {
      arrivals.remove(arrival);
      GameServer.closeQuietly(arrival.channel);
    }
  }

  /** A relay session: one that is or was here already, one that's over, or a new client. */
  private void welcome(Arrival arrival) throws IOException {
    String[] words = arrival.line.toString().split(" ");
    if (words.length != 6
        || !words[0].equals(Handshake.VERSION)
        || !Handshake.matches(
            Handshake.relayProof(secret, arrival.nonce, words[1], words[2], words[3], words[4]),
            words[5])) {
      if (Frames.millis() - lastRefusal >= REFUSAL_LOG_MILLIS) {
        lastRefusal = Frames.millis();
        GameLog.at(server.database().config(), LogCategory.SECURITY, Level.WARN)
            .addKeyValue("address", arrival.channel.getRemoteAddress())
            .log("refused a relay connection: it doesn't know the secret");
      }
      throw new IOException("not our relay");
    }
    String session = words[2];
    Descriptor known = null;
    for (Descriptor d : server.descriptors()) {
      if (session.equals(d.session)) {
        known = d;
      }
    }
    String received = Long.toString(known == null ? Handshake.NEW_SESSION : known.received);
    String proof = Handshake.serverProof(secret, arrival.nonce, words[1], session, received);
    say(arrival.channel, Handshake.VERSION + " " + received + " " + proof);
    if (known != null) {
      if (known.channel != null) {
        detach(known); // the relay has noticed first that the old connection is dead
      }
      known.resume(Handshake.count(words[4]));
      known.attach(arrival.channel, arrival.key, Frames.millis());
      known.flush(); // at once: what is begun isn't dropped
      return;
    }
    if (closedSessions.contains(session)) {
      arrival.channel.write(Frames.close());
      end(arrival.channel, arrival.key, session);
      return;
    }
    server.connect(arrival.channel, arrival.key, session, parseAddress(words[3]), words[3]);
  }

  /** Reads what the relay sends for {@code d}; false if the connection is lost. */
  boolean read(Descriptor d) {
    try {
      if (d.channel.read(readBuffer.clear()) < 0) {
        return false;
      }
      d.lastHeard = Frames.millis();
      if (d.receiveFrames(readBuffer.flip())) {
        GameServer.undoAutoDark(d);
      }
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /** {@code d}'s relay connection is lost; the session waits for the next one. */
  static void detach(Descriptor d) {
    GameServer.closeQuietly(d.channel);
    d.detach(Frames.millis());
  }

  /**
   * {@code d}'s session is over: after our CLOSE, waits for the relay to close, since closing first
   * with something of the client's unread would make TCP forget what's still on the way. Without a
   * CLOSE sent ({@code closeSent} false), the session is only remembered as over.
   */
  void end(Descriptor d, boolean closeSent) {
    if (closeSent) {
      end(d.channel, d.key, d.session);
    } else {
      closedSessions.add(d.session);
    }
  }

  /** {@link #end(Descriptor, boolean)} for a connection that never became a descriptor. */
  void end(SocketChannel channel, SelectionKey key, String session) {
    closedSessions.add(session);
    try {
      channel.shutdownOutput();
      key.interestOps(SelectionKey.OP_READ);
      endings.add(new Ending(channel, key, session, Frames.millis()));
    } catch (IOException e) {
      GameServer.closeQuietly(channel);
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
      GameServer.closeQuietly(ending.channel());
    }
  }

  /** Once a second: signs of life, and giving up on connections and sessions without any. */
  void check() {
    long now = Frames.millis();
    for (Descriptor d : List.copyOf(server.descriptors())) {
      if (d.session == null) {
        continue;
      }
      if (d.channel == null) {
        if (now - d.awaySince > sessionWait) {
          server.shutdownSocket(d, GameServer.Reason.SOCKDIED);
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
        GameServer.closeQuietly(arrival.channel);
      }
    }
    for (Ending ending : List.copyOf(endings)) {
      if (now - ending.since() > Frames.HANDSHAKE_MILLIS) {
        endings.remove(ending);
        GameServer.closeQuietly(ending.channel());
      }
    }
  }

  /**
   * {@code dump_restart_db}: ends this side of every relay connection, takes in what the relay had
   * still sent, and with {@code restarting} returns the sessions for the next server (else null).
   * Nobody is told anything: their connections live on. Without a restart it only lets the relay
   * hear the last CLOSEs.
   */
  RestartState handOver(Selector selector, boolean restarting) throws IOException {
    List<Descriptor> descriptors = server.descriptors();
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
          GameServer.closeQuietly(d.channel);
        }
      }
    }
    long start = Frames.millis();
    while (!open.isEmpty() || !endings.isEmpty()) {
      long left = HAND_OVER_MILLIS - (Frames.millis() - start);
      if (left <= 0) {
        break;
      }
      selector.select(left);
      Set<SelectionKey> ready = selector.selectedKeys();
      for (Descriptor d : List.copyOf(open)) {
        if (ready.contains(d.key) && !read(d)) {
          GameServer.closeQuietly(d.channel);
          open.remove(d);
        }
      }
      readEndings(ready);
      ready.clear();
    }
    for (Ending ending : endings) {
      GameServer.closeQuietly(ending.channel());
    }
    if (!restarting) {
      return null;
    }
    List<RestartState.Session> sessions = new ArrayList<>();
    for (Descriptor d : descriptors) {
      if (d.channel != null) {
        detach(d);
      }
      sessions.add(session(d));
    }
    var db = server.database();
    return new RestartState(
        db.startTime().getEpochSecond(),
        db.restarts(),
        db.doingHeader(),
        server.recordPlayers,
        sessions,
        List.copyOf(closedSessions));
  }

  private static RestartState.Session session(Descriptor d) {
    return RestartState.Session.builder()
        .key(d.session)
        .address(d.address)
        .number(d.number)
        .player(d.player == null ? -1 : d.player.getDbRef().number())
        .playerName(d.player == null ? null : d.player.getName())
        .connectedAt(d.connectedAt)
        .lastTime(d.lastTime)
        .commandCount(d.commandCount)
        .timeout(d.timeout)
        .hostInfo(d.hostInfo)
        .autoDark(d.autoDark)
        .puebloClient(d.puebloClient)
        .gone(d.gone)
        .doing(d.doing)
        .outputPrefix(d.outputPrefix)
        .outputSuffix(d.outputSuffix)
        .received(d.received)
        .sentAcked(d.sentAcked)
        .sent(d.sentOutput())
        .input(d.unreadInput())
        .output(d.unsentOutput())
        .build();
  }

  /**
   * {@code load_restart_db}'s sessions: a descriptor for each, waiting for the relay, but for those
   * whose player didn't survive (see {@link RestartState#playerOf}), which are over.
   */
  List<Descriptor> restore(RestartState state) {
    var db = server.database();
    var config = db.config();
    closedSessions.addAll(state.closed());
    List<Descriptor> restored = new ArrayList<>();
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
      d.awaySince = Frames.millis();
      d.doing = s.doing();
      d.outputPrefix = s.outputPrefix();
      d.outputSuffix = s.outputSuffix();
      d.received = s.received();
      d.restoreSent(s.sentAcked(), s.sent());
      d.queueWrite(s.output());
      d.receive(s.input(), s.input().length);
      restored.add(d);
    }
    return restored;
  }

  private static InetAddress parseAddress(String address) {
    try {
      return InetAddress.getByName(address); // a literal: no lookup
    } catch (UnknownHostException e) {
      return null;
    }
  }
}
