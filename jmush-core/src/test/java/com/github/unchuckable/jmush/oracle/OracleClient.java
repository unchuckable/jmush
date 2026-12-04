package com.github.unchuckable.jmush.oracle;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A minimal telnet client for driving a running TinyMUSH server (the compatibility oracle). Not
 * thread-safe; one client per session.
 *
 * <p>Where the oracle is comes from {@code ORACLE_HOST}/{@code ORACLE_PORT}/{@code
 * ORACLE_USER}/{@code ORACLE_PASS} ({@link #HOST} etc.; default a local dev build as God). The
 * harness logs in with well-known passwords and runs {@code @admin}, {@code @wipe} and {@code
 * @dbck}, so it refuses a host that isn't a loopback address unless {@code ORACLE_ALLOW_REMOTE=true}
 * or {@code -Doracle.allowRemote=true} says that's intended.
 */
final class OracleClient implements Closeable {

  static final String HOST = env("ORACLE_HOST", "127.0.0.1");
  static final int PORT = Integer.parseInt(env("ORACLE_PORT", "6250"));
  static final String USER = env("ORACLE_USER", "#1");
  static final String PASSWORD = env("ORACLE_PASS", "potrzebie");

  private static final Charset MUSH_CHARSET = StandardCharsets.ISO_8859_1;
  private static final int CONNECT_TIMEOUT_MILLIS = 5000;

  /** How long the server may stay silent while a reply is due. */
  private static final int RESPONSE_TIMEOUT_MILLIS = 3000;

  /** How long one {@link #command}'s whole reply may take, however steadily it trickles in. */
  private static final long REPLY_DEADLINE_MILLIS = 60_000;

  /**
   * Raised at login (see {@link #login}). TinyMUSH throttles each connection to {@code
   * command_quota_max} (default 100) queued commands, refilled by {@code command_quota_increment}
   * (default 1) per {@code timeslice} (default 1s) -- so past the first 100 commands a session runs
   * at one command per second, and each {@link #eval} costs two. This only throttles input; it
   * doesn't affect what any command evaluates to.
   */
  private static final int COMMAND_QUOTA = 1_000_000;

  private final Socket socket;
  private final BufferedReader in;
  private final OutputStream out;

  /** Connects to the configured oracle ({@link #HOST}:{@link #PORT}). */
  OracleClient() throws IOException {
    this(HOST, PORT);
  }

  OracleClient(String host, int port) throws IOException {
    requireLoopback(host);
    socket = new Socket();
    try {
      socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS);
      in = new BufferedReader(new InputStreamReader(socket.getInputStream(), MUSH_CHARSET));
      out = socket.getOutputStream();
    } catch (IOException e) {
      socket.close();
      throw e;
    }
  }

  /** Whether a raw socket connection to the configured oracle succeeds (no login, no checks). */
  static boolean isReachable() {
    try (Socket probe = new Socket()) {
      probe.connect(new InetSocketAddress(HOST, PORT), 500);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Logs in as the configured user ({@link #USER}), discards the welcome banner and connect noise,
   * and lifts the server's command-rate quota (see {@link #COMMAND_QUOTA}) via {@code @admin},
   * which needs a wizard login (the default oracle user {@code #1} is God). The quota change is
   * server-wide and lasts until the server restarts; on a non-wizard login it's refused and
   * sessions just stay throttled.
   *
   * <p>The quota commands go through {@link #command}, whose sentinels also swallow the welcome
   * banner and connect noise.
   */
  void login() throws IOException {
    sendLine("connect " + USER + " " + PASSWORD);
    command("@admin command_quota_max=" + COMMAND_QUOTA);
    command("@admin command_quota_increment=" + COMMAND_QUOTA);
  }

  /**
   * Logs in as an ordinary (non-wizard) player. The command-rate quota is server-wide, so it's
   * already lifted by the wizard session that {@link #login} opened first.
   */
  void loginPlayer(String name, String password) throws IOException {
    sendLine("connect " + name + " " + password);
    command("");
  }

  /**
   * Evaluates a mushcode snippet via {@code think} and returns its raw output (CRLFs preserved
   * as-is), with exactly the one trailing CRLF that {@code notify()} itself appends stripped off.
   */
  String eval(String mushcode) throws IOException {
    String raw = command("think " + mushcode);
    if (raw.endsWith("\r\n")) {
      return raw.substring(0, raw.length() - 2);
    }
    if (raw.endsWith("\n") || raw.endsWith("\r")) {
      return raw.substring(0, raw.length() - 1);
    }
    return raw;
  }

  /**
   * Sends one raw command line and returns everything the server sent this connection in response
   * (raw, CRLFs included). The command is bracketed by two unique sentinel {@code think}s, and only
   * the text between their echoes is returned -- so leftover output from earlier commands (e.g.
   * world setup's {@code Set.} replies) can't leak into it. TinyMUSH processes one connection's
   * commands in order, so the second sentinel's echo means the command's output is complete. Read
   * as raw characters, not line by line, so embedded line endings (mushcode's {@code %r}) survive
   * exactly.
   *
   * @throws IllegalArgumentException if {@code line} holds a CR or LF, which would send the rest as
   *     further commands
   */
  /** Output received outside {@link #command}'s sentinels, for the next {@link #drain}. */
  private final StringBuilder unclaimed = new StringBuilder();

  String command(String line) throws IOException {
    requireOneLine(line);
    String token = "ORACLE-" + System.nanoTime();
    String startLine = token + "-START\r\n";
    String endLine = token + "-END\r\n";
    sendLine("think " + token + "-START");
    sendLine(line);
    sendLine("think " + token + "-END");

    StringBuilder raw = new StringBuilder();
    socket.setSoTimeout(RESPONSE_TIMEOUT_MILLIS);
    long deadline = System.nanoTime() + REPLY_DEADLINE_MILLIS * 1_000_000;
    char[] buf = new char[1024];
    int n;
    while (System.nanoTime() - deadline < 0 && (n = readRawOrEnd(buf)) != -1) {
      raw.append(buf, 0, n);
      int end = raw.indexOf(endLine);
      if (end >= 0) {
        int start = raw.indexOf(startLine);
        if (start < 0 || start > end) {
          throw new IOException("oracle response lost its start sentinel for: " + line);
        }
        // what came before the start or after the end (queued commands' output) isn't the
        // command's: it's kept for the next drain()
        unclaimed.append(raw, 0, start).append(raw, end + endLine.length(), raw.length());
        return raw.substring(start + startLine.length(), end);
      }
    }
    throw new IOException("oracle response timed out for: " + line);
  }

  /**
   * Everything this connection received since the last {@link #command}/{@link #drain} (raw, CRLFs
   * included): what other players' commands sent it. A sentinel {@code think} closes it off, so all
   * output the server queued before it is included.
   */
  String drain() throws IOException {
    String token = "ORACLE-" + System.nanoTime();
    String endLine = token + "-END\r\n";
    sendLine("think " + token + "-END");
    StringBuilder raw = new StringBuilder();
    socket.setSoTimeout(RESPONSE_TIMEOUT_MILLIS);
    long deadline = System.nanoTime() + REPLY_DEADLINE_MILLIS * 1_000_000;
    char[] buf = new char[1024];
    int n;
    while (System.nanoTime() - deadline < 0 && (n = readRawOrEnd(buf)) != -1) {
      raw.append(buf, 0, n);
      int end = raw.indexOf(endLine);
      if (end >= 0) {
        String drained = unclaimed + raw.substring(0, end);
        unclaimed.setLength(0);
        unclaimed.append(raw, end + endLine.length(), raw.length());
        return drained;
      }
    }
    throw new IOException("oracle drain timed out");
  }

  private int readRawOrEnd(char[] buf) throws IOException {
    try {
      return in.read(buf);
    } catch (SocketTimeoutException e) {
      return -1;
    }
  }

  void quit() throws IOException {
    sendLine("QUIT");
  }

  private void sendLine(String line) throws IOException {
    requireOneLine(line);
    out.write((line + "\r\n").getBytes(MUSH_CHARSET));
    out.flush();
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }

  private static void requireOneLine(String line) {
    if (line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0) {
      throw new IllegalArgumentException("a line break would send a second command: " + line);
    }
  }

  /** Refuses a non-loopback {@code host} unless remote oracles are explicitly allowed. */
  static void requireLoopback(String host) throws IOException {
    if (Boolean.getBoolean("oracle.allowRemote")
        || "true".equalsIgnoreCase(System.getenv("ORACLE_ALLOW_REMOTE"))) {
      return;
    }
    for (InetAddress address : InetAddress.getAllByName(host)) {
      if (!address.isLoopbackAddress()) {
        throw new IOException(
            "refusing non-loopback oracle "
                + host
                + " ("
                + address.getHostAddress()
                + "): the harness logs in with fixed passwords and runs @admin/@wipe/@dbck;"
                + " set ORACLE_ALLOW_REMOTE=true or -Doracle.allowRemote=true if intended");
      }
    }
  }

  private static String env(String name, String defaultValue) {
    String value = System.getenv(name);
    return value != null ? value : defaultValue;
  }
}
