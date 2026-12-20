package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Holds the players' connections in front of a server that may restart: every client gets a
 * connection of its own to the server's Unix socket (see {@link Frames}), so a slow client only
 * holds up itself. While there is no server, clients just wait -- what they type stays unread --
 * and are connected again, under the same session key, when one listens. It knows nothing of telnet
 * or the game, and depends on nothing else in jmush.
 *
 * <p>One thread, in {@link #run}; {@link #stop} may come from any.
 */
public final class Relay {

  private static final long RETRY_MILLIS = 100;

  /** How long a client the server has closed may take to read what's left for it. */
  private static final long LINGER_MILLIS = 10_000;

  private static final int BUFFER = 16 * 1024;

  private static final class Session {
    final String key;
    final String address;
    final SocketChannel client;
    final SelectionKey clientKey;

    /** From the client, for the server; and from the server, for the client. Both in write mode. */
    final ByteBuffer up = ByteBuffer.allocate(BUFFER);

    final ByteBuffer down = ByteBuffer.allocate(BUFFER);

    SocketChannel server;
    SelectionKey serverKey;
    ByteBuffer greeting;

    /** The frame header being read, and what's left of the frame's data. */
    final ByteBuffer head = ByteBuffer.allocate(Frames.HEADER_LENGTH);

    int left;

    /** The client has gone. */
    boolean gone;

    /** When to give up delivering {@link #down} after the server's CLOSE; 0 before it. */
    long closeBy;

    Session(String key, String address, SocketChannel client, SelectionKey clientKey) {
      this.key = key;
      this.address = address;
      this.client = client;
      this.clientKey = clientKey;
    }
  }

  private final Path serverSocket;
  private final String prefix = Long.toHexString(new SecureRandom().nextLong());
  private final List<Session> sessions = new ArrayList<>();
  private final ByteBuffer buffer = ByteBuffer.allocate(BUFFER);
  private final Selector selector;
  private final ServerSocketChannel listener;
  private final SelectionKey listenerKey;
  private long lastNumber;
  private long nextTry;
  private volatile boolean stopping;

  /** Listens on {@code address} for clients of the server at {@code serverSocket}. */
  public Relay(SocketAddress address, Path serverSocket) throws IOException {
    this.serverSocket = serverSocket;
    selector = Selector.open();
    listener = ServerSocketChannel.open();
    listener.setOption(StandardSocketOptions.SO_REUSEADDR, true);
    listener.bind(address);
    listener.configureBlocking(false);
    listenerKey = listener.register(selector, SelectionKey.OP_ACCEPT);
  }

  public int port() throws IOException {
    return ((InetSocketAddress) listener.getLocalAddress()).getPort();
  }

  /** Ends {@link #run}: what the server has closed is still delivered, everyone else dropped. */
  public void stop() {
    stopping = true;
    selector.wakeup();
  }

  public void run() throws IOException {
    try {
      while (!stopping || sessions.stream().anyMatch(s -> s.closeBy != 0 || s.server != null)) {
        long now = System.nanoTime() / 1_000_000;
        connectServer(now);
        long timeout = prepare(now);
        selector.select(timeout);
        if (listenerKey.isValid() && listenerKey.isAcceptable()) {
          accept();
        }
        for (Session s : List.copyOf(sessions)) {
          serve(s);
        }
        selector.selectedKeys().clear();
      }
    } finally {
      for (Session s : List.copyOf(sessions)) {
        remove(s);
      }
      listener.close();
      selector.close();
    }
  }

  private void accept() throws IOException {
    SocketChannel client = listener.accept();
    if (client == null) {
      return;
    }
    try {
      client.configureBlocking(false);
      client.setOption(StandardSocketOptions.TCP_NODELAY, true);
      String address =
          ((InetSocketAddress) client.getRemoteAddress()).getAddress().getHostAddress();
      SelectionKey key = client.register(selector, 0);
      sessions.add(new Session(prefix + "-" + ++lastNumber, address, client, key));
    } catch (IOException e) {
      client.close();
    }
  }

  /** Connects the sessions without a server; after a failure, not again for a moment. */
  private void connectServer(long now) {
    if (stopping || now < nextTry) {
      return;
    }
    for (Session s : sessions) {
      if (s.server != null || s.closeBy != 0) {
        continue;
      }
      SocketChannel channel = null;
      try {
        channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        channel.connect(UnixDomainSocketAddress.of(serverSocket));
        channel.configureBlocking(false);
        s.serverKey = channel.register(selector, 0);
        s.server = channel;
        s.greeting = ByteBuffer.wrap(Frames.greeting(s.key, s.address));
      } catch (IOException e) {
        close(channel);
        nextTry = now + RETRY_MILLIS;
        return;
      }
    }
  }

  /** Sets what each session waits for; returns the longest wait (0: no limit). */
  private long prepare(long now) {
    long timeout = 0;
    for (Session s : List.copyOf(sessions)) {
      if ((s.gone && (s.server == null || s.up.position() == 0))
          || (s.closeBy != 0 && (s.down.position() == 0 || now >= s.closeBy))) {
        remove(s);
        continue;
      }
      boolean read = s.server != null && s.up.hasRemaining() && !s.gone;
      s.clientKey.interestOps(
          (read ? SelectionKey.OP_READ : 0) | (s.down.position() > 0 ? SelectionKey.OP_WRITE : 0));
      if (s.server != null) {
        boolean write = s.greeting.hasRemaining() || s.up.position() > 0;
        s.serverKey.interestOps(
            (s.down.hasRemaining() ? SelectionKey.OP_READ : 0)
                | (write ? SelectionKey.OP_WRITE : 0));
      } else {
        timeout = RETRY_MILLIS;
      }
    }
    return timeout;
  }

  private void serve(Session s) {
    if (s.server != null && s.serverKey.isValid()) {
      try {
        if (s.serverKey.isWritable()) {
          s.server.write(s.greeting);
          if (!s.greeting.hasRemaining()) {
            drain(s.up, s.server);
          }
        }
      } catch (IOException e) {
        // the server is going away; what it had to say is still there to read
      }
      try {
        if (s.serverKey.isReadable() && !readServer(s)) {
          dropServer(s);
        }
      } catch (IOException e) {
        dropServer(s);
      }
    }
    try {
      if (s.clientKey.isWritable()) {
        drain(s.down, s.client);
      }
      if (s.clientKey.isReadable() && s.client.read(s.up) < 0) {
        s.gone = true;
      }
    } catch (IOException e) {
      remove(s);
    }
  }

  private static void drain(ByteBuffer buffer, SocketChannel to) throws IOException {
    buffer.flip();
    try {
      to.write(buffer);
    } finally {
      buffer.compact();
    }
  }

  /** Reads no more than the client's buffer holds, and takes the frames apart; false at the end. */
  private boolean readServer(Session s) throws IOException {
    buffer.clear().limit(s.down.remaining());
    if (s.server.read(buffer) < 0) {
      return false;
    }
    buffer.flip();
    while (buffer.hasRemaining()) {
      if (s.left > 0) {
        int n = Math.min(s.left, buffer.remaining());
        s.down.put(buffer.slice(buffer.position(), n));
        buffer.position(buffer.position() + n);
        s.left -= n;
        continue;
      }
      s.head.put(buffer.get());
      if (s.head.hasRemaining()) {
        continue;
      }
      s.head.flip();
      byte type = s.head.get();
      int length = s.head.getInt();
      s.head.clear();
      if (type == Frames.CLOSE) {
        s.closeBy = System.nanoTime() / 1_000_000 + LINGER_MILLIS;
        return false;
      }
      if (type != Frames.DATA || length < 0) {
        throw new IOException("not a frame");
      }
      s.left = length;
    }
    return true;
  }

  private void dropServer(Session s) {
    close(s.server);
    s.server = null;
    s.serverKey = null;
    s.head.clear();
    s.left = 0;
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
