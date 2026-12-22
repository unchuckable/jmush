package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.function.Consumer;

/**
 * Accepts a listener's connections in a selector loop that must survive when that fails, as it does
 * while the process has no file descriptors left. The waiting connection keeps the listener ready,
 * so after a failure it isn't listened to for a moment rather than tried again and again. Used by
 * the loop's thread only.
 */
public final class Acceptor {

  static final long PAUSE_MILLIS = 1000;

  /** Failures are reported once in this time. */
  static final long REPORT_MILLIS = 60_000;

  /** Where connections come from: {@code ServerSocketChannel.accept}. */
  interface Source {
    SocketChannel accept() throws IOException;
  }

  private final Source source;
  private final SelectionKey key;
  private final Consumer<IOException> report;
  private boolean paused;
  private long pausedSince;
  private boolean reported;
  private long lastReport;

  /**
   * For {@code listener}, registered for {@code OP_ACCEPT} as {@code key}; {@code report} logs a
   * failure.
   */
  public Acceptor(ServerSocketChannel listener, SelectionKey key, Consumer<IOException> report) {
    this(listener::accept, key, report);
  }

  Acceptor(Source source, SelectionKey key, Consumer<IOException> report) {
    this.source = source;
    this.key = key;
    this.report = report;
  }

  /** The next waiting connection; {@code null} if there is none or accepting it failed. */
  public SocketChannel accept() {
    try {
      return source.accept();
    } catch (IOException e) {
      failed(e, Frames.millis());
      return null;
    }
  }

  private void failed(IOException e, long now) {
    if (key.isValid()) {
      key.interestOps(0);
      paused = true;
      pausedSince = now;
    }
    if (!reported || now - lastReport >= REPORT_MILLIS) {
      reported = true;
      lastReport = now;
      report.accept(e);
    }
  }

  /**
   * Listens again once the pause after a failure is over; call it before every {@code select}.
   *
   * @return how long that {@code select} may take: {@code timeout} (0: no limit), or less to be
   *     back at the end of the pause
   */
  public long resume(long timeout) {
    return resume(timeout, Frames.millis());
  }

  long resume(long timeout, long now) {
    if (!paused) {
      return timeout;
    }
    long left = pausedSince + PAUSE_MILLIS - now;
    if (left > 0) {
      return timeout == 0 ? left : Math.min(timeout, left);
    }
    paused = false;
    if (key.isValid()) {
      key.interestOps(SelectionKey.OP_ACCEPT);
    }
    return timeout;
  }
}
