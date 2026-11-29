package com.github.unchuckable.jmush.oracle;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A minimal telnet client for driving a running TinyMUSH server (the compatibility oracle). Not
 * thread-safe; one client per session.
 */
public class OracleClient implements Closeable {

  private static final Charset MUSH_CHARSET = StandardCharsets.ISO_8859_1;
  private static final int RESPONSE_TIMEOUT_MILLIS = 3000;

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

  public OracleClient(String host, int port) throws IOException {
    socket = new Socket(host, port);
    in = new BufferedReader(new InputStreamReader(socket.getInputStream(), MUSH_CHARSET));
    out = socket.getOutputStream();
  }

  /**
   * Logs in, discards the welcome banner and connect noise, and lifts the server's command-rate
   * quota (see {@link #COMMAND_QUOTA}) via {@code @admin}, which needs a wizard login (the default
   * oracle user {@code #1} is God). The quota change is server-wide and lasts until the server
   * restarts; on a non-wizard login it's refused and sessions just stay throttled.
   *
   * <p>The quota commands go through {@link #command}, whose sentinels also swallow the welcome
   * banner and connect noise.
   */
  public void login(String name, String password) throws IOException {
    sendLine("connect " + name + " " + password);
    command("@admin command_quota_max=" + COMMAND_QUOTA);
    command("@admin command_quota_increment=" + COMMAND_QUOTA);
  }

  /**
   * Logs in as an ordinary (non-wizard) player. The command-rate quota is server-wide, so it's
   * already lifted by the wizard session that {@link #login} opened first.
   */
  public void loginPlayer(String name, String password) throws IOException {
    sendLine("connect " + name + " " + password);
    command("");
  }

  /**
   * Evaluates a mushcode snippet via {@code think} and returns its raw output (CRLFs preserved
   * as-is), with exactly the one trailing CRLF that {@code notify()} itself appends stripped off.
   */
  public String eval(String mushcode) throws IOException {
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
   */
  public String command(String line) throws IOException {
    String token = "ORACLE-" + System.nanoTime();
    String startLine = token + "-START\r\n";
    String endLine = token + "-END\r\n";
    sendLine("think " + token + "-START");
    sendLine(line);
    sendLine("think " + token + "-END");

    StringBuilder raw = new StringBuilder();
    socket.setSoTimeout(RESPONSE_TIMEOUT_MILLIS);
    char[] buf = new char[1024];
    int n;
    while ((n = readRawOrEnd(buf)) != -1) {
      raw.append(buf, 0, n);
      int end = raw.indexOf(endLine);
      if (end >= 0) {
        int start = raw.indexOf(startLine);
        if (start < 0 || start > end) {
          throw new IOException("oracle response lost its start sentinel for: " + line);
        }
        return raw.substring(start + startLine.length(), end);
      }
    }
    throw new IOException("oracle response timed out for: " + line);
  }

  private int readRawOrEnd(char[] buf) throws IOException {
    try {
      return in.read(buf);
    } catch (SocketTimeoutException e) {
      return -1;
    }
  }

  public void quit() throws IOException {
    sendLine("QUIT");
  }

  private void sendLine(String line) throws IOException {
    out.write((line + "\r\n").getBytes(MUSH_CHARSET));
    out.flush();
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }
}
