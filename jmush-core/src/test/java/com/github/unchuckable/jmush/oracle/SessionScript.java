package com.github.unchuckable.jmush.oracle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A scripted session of several connections, typed line by line at a server over real sockets --
 * the oracle to record it ({@link SessionFixtureRecorder}), a jmush {@code GameServer} to replay it
 * ({@link SessionOracleTest}). For behavior that lives on connections, which the corpus's {@code
 * think} framing can't show: every byte each connection receives after each line is compared.
 */
final class SessionScript {

  private static final Gson GSON =
      new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

  String notes;

  /** Typed first, on both sides; what they print is discarded. */
  List<Step> setup;

  List<Step> steps;

  /** Typed by {@code g} on the oracle before and after a recording, their output ignored. */
  List<String> cleanup;

  /** One line typed on one connection. */
  static final class Step {
    /**
     * The connection's key. {@code g} is God's; {@code sync} one the steps don't use, for the
     * replay's round trips; keys starting with the same letter are one player's.
     */
    String as;

    /** Opens the connection {@link #as} first (the line then logs in). */
    boolean open;

    /** The line; {@code <<key>>} is the dbref {@link #ref} found for {@code key}. */
    String line;

    /** In the setup: the line is an expression whose value is the dbref of this key. */
    String ref;

    /**
     * The line logs in, out or closes the connection: what the connection itself gets differs
     * between the servers' text files and worlds, so only the program prompt at the end and the
     * closing are kept.
     */
    boolean screen;

    /**
     * The line logs in: the connection's own output counts from this text on, leaving out the
     * server's text files before it.
     */
    String from;

    /**
     * Seconds that pass after the line before the next step: on the oracle real ones, in a replay
     * the server's clock is moved.
     */
    int wait;

    /** What each connection received, by key; those that got nothing are left out. */
    Map<String, String> expected;
  }

  static SessionScript load(Path path) throws IOException {
    try (BufferedReader in = Files.newBufferedReader(path)) {
      return GSON.fromJson(in, SessionScript.class);
    }
  }

  void save(Path path) throws IOException {
    Files.writeString(path, GSON.toJson(this) + "\n");
  }

  /** The script's connections to one server. */
  static final class Runner implements Closeable {

    private static final String GOAHEAD = "\377\371";
    private static final String PROMPT = "> <GA>";
    private static final String CLOSED = "<closed>";
    private static final long TIMEOUT_MILLIS = 5000;

    /** Recording: how long everything must be silent before a step counts as over. */
    private static final long QUIET_MILLIS = 500;

    private static final Pattern REF = Pattern.compile("REF (#\\d+)\r\n");

    /** The mailer's notices at login and disconnection: a module of its own in jmush. */
    private static final Pattern MAIL = Pattern.compile("MAIL: [^\\r]*\\r\\n");

    /** {@code record_login}'s site and time. */
    private static final Pattern LOGIN =
        Pattern.compile("from \\S+ on \\w{3} \\w{3} [ \\d]\\d [\\d:]{8} \\d{4}");

    private static final Pattern DBREF = Pattern.compile("#\\d+");

    private final String host;
    private final int port;
    private final Map<String, Connection> connections = new LinkedHashMap<>();
    private final Map<String, String> refs = new LinkedHashMap<>();
    private final Map<String, String> keys = new LinkedHashMap<>();
    private int sentinels;

    // guards every connection's buffer
    private final Object lock = new Object();
    private long lastArrival;

    Runner(String host, int port) {
      this.host = host;
      this.port = port;
    }

    /** A socket whose thread collects what arrives. */
    private final class Connection {
      final Socket socket;
      final StringBuilder received = new StringBuilder();
      boolean closed;

      Connection() throws IOException {
        socket = new Socket(host, port);
        InputStream in = socket.getInputStream();
        Thread reader = new Thread(() -> read(in), "session-reader");
        reader.setDaemon(true);
        reader.start();
      }

      private void read(InputStream in) {
        byte[] buffer = new byte[8192];
        while (true) {
          int n;
          try {
            n = in.read(buffer);
          } catch (IOException e) {
            n = -1;
          }
          synchronized (lock) {
            lastArrival = System.nanoTime();
            if (n < 0) {
              closed = true;
            } else {
              received.append(new String(buffer, 0, n, StandardCharsets.ISO_8859_1));
            }
            lock.notifyAll();
          }
          if (n < 0) {
            return;
          }
        }
      }

      void send(String line) throws IOException {
        socket.getOutputStream().write((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
      }
    }

    private interface Condition {
      boolean holds();
    }

    /** Waits for {@code condition}, checked whenever something arrives; false after the timeout. */
    private boolean await(Condition condition) {
      long end = System.nanoTime() + TIMEOUT_MILLIS * 1_000_000;
      synchronized (lock) {
        while (!condition.holds()) {
          long left = (end - System.nanoTime()) / 1_000_000;
          if (left <= 0) {
            return false;
          }
          try {
            lock.wait(left);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
          }
        }
        return true;
      }
    }

    private void awaitQuiet() throws IOException {
      try {
        synchronized (lock) {
          lastArrival = System.nanoTime();
          while (true) {
            long left = QUIET_MILLIS - (System.nanoTime() - lastArrival) / 1_000_000;
            if (left <= 0) {
              return;
            }
            lock.wait(left);
          }
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException(e);
      }
    }

    /** Has {@code c}'s player think a marker and takes it out again; false if it never comes. */
    private boolean sync(Connection c) throws IOException {
      String marker = "SYNC-" + ++sentinels + "-\r\n";
      c.send("think " + marker.trim());
      boolean came = await(() -> c.received.indexOf(marker) >= 0);
      synchronized (lock) {
        for (Connection each : connections.values()) {
          int at = each.received.indexOf(marker);
          if (at >= 0) {
            each.received.delete(at, at + marker.length());
          }
        }
      }
      return came;
    }

    private Connection send(Step step) throws IOException {
      if (step.open) {
        Connection old = connections.put(step.as, new Connection());
        if (old != null) {
          old.socket.close();
        }
      }
      Connection c = connections.get(step.as);
      String line = step.line;
      for (Map.Entry<String, String> ref : refs.entrySet()) {
        line = line.replace("<<" + ref.getKey() + ">>", ref.getValue());
      }
      if (line.contains("<<")) {
        throw new IOException("unknown key in " + step.line);
      }
      c.send(line);
      return c;
    }

    void setup(List<Step> setup) throws IOException {
      for (Step step : setup) {
        if (step.ref == null) {
          if (!sync(send(step))) {
            throw new IOException("no answer after setup line " + step.line);
          }
          continue;
        }
        Connection c = connections.get(step.as);
        synchronized (lock) {
          c.received.setLength(0);
        }
        c.send("think REF [" + step.line + "]");
        if (!await(() -> REF.matcher(c.received).find())) {
          throw new IOException("no dbref for " + step.ref + ": " + c.received);
        }
        synchronized (lock) {
          Matcher m = REF.matcher(c.received);
          m.find();
          refs.put(step.ref, m.group(1));
          keys.put(m.group(1), "<<" + step.ref + ">>");
        }
      }
      awaitQuiet();
      synchronized (lock) {
        connections.values().forEach(c -> c.received.setLength(0));
      }
    }

    /** God's {@code lines}, whatever they answer. */
    void cleanup(List<String> lines) throws IOException {
      if (!connections.containsKey("g")) {
        return;
      }
      for (String line : lines) {
        Step step = new Step();
        step.as = "g";
        step.line = line;
        try {
          send(step);
        } catch (IOException e) {
          continue; // a key not found yet
        }
        sync(connections.get("g"));
      }
    }

    /** Types {@code step} and returns what everyone gets until all is silent. */
    Map<String, String> record(Step step) throws IOException {
      send(step);
      if (step.wait > 0) {
        try {
          Thread.sleep(step.wait * 1000L);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException(e);
        }
      }
      awaitQuiet();
      return take(step);
    }

    /**
     * Types {@code step} and returns what everyone got once the recorded output (or the timeout)
     * has arrived; output beyond it that comes later shows up in a following step.
     */
    Map<String, String> replay(Step step, IntConsumer moveClock) throws IOException {
      Connection c = send(step);
      if (step.wait > 0) {
        sync(connections.get("sync"));
        moveClock.accept(step.wait);
      }
      if (step.screen) {
        String own = step.expected.getOrDefault(step.as, "");
        if (own.endsWith(CLOSED)) {
          await(() -> c.closed);
        } else if (own.endsWith(PROMPT)) {
          await(() -> show(step, step.as, c).endsWith(PROMPT));
        } else if (step.line.contains("connect ")) {
          sync(c);
        } else {
          c.send("WHO");
          await(() -> c.received.indexOf("logged in") >= 0);
        }
      }
      await(
          () ->
              step.expected.entrySet().stream()
                  .allMatch(
                      e -> {
                        Connection each = connections.get(e.getKey());
                        return each != null
                            && show(step, e.getKey(), each).length() >= e.getValue().length();
                      }));
      // a round trip or two, so that output nobody expects is there to be seen
      for (int i = 0; i < 2; i++) {
        sync(connections.get("sync"));
      }
      return take(step);
    }

    private Map<String, String> take(Step step) {
      Map<String, String> got = new LinkedHashMap<>();
      synchronized (lock) {
        for (Map.Entry<String, Connection> e : connections.entrySet()) {
          String text = show(step, e.getKey(), e.getValue());
          e.getValue().received.setLength(0);
          if (!text.isEmpty()) {
            got.put(e.getKey(), text);
          }
        }
        connections.values().removeIf(c -> c.closed);
      }
      return got;
    }

    private String show(Step step, String key, Connection c) {
      synchronized (lock) {
        String text = c.received.toString().replace(GOAHEAD, "<GA>");
        // another connection of the player hears of the login too (the previous one, the look)
        if (step.screen
            && (key.equals(step.as) || !text.isEmpty() && key.charAt(0) == step.as.charAt(0))) {
          text = "<screen>" + (text.endsWith(PROMPT) ? PROMPT : "");
        }
        if (step.from != null && key.equals(step.as)) {
          int start = text.indexOf(step.from);
          text = start < 0 ? "" : text.substring(start);
        }
        text = MAIL.matcher(text).replaceAll("");
        text = LOGIN.matcher(text).replaceAll("from <site> on <time>");
        text =
            DBREF
                .matcher(text)
                .replaceAll(m -> Matcher.quoteReplacement(keys.getOrDefault(m.group(), m.group())));
        return c.closed ? text + CLOSED : text;
      }
    }

    @Override
    public void close() throws IOException {
      for (Connection c : connections.values()) {
        c.socket.close();
      }
    }
  }
}
