package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.Security;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a {@link Relay}: {@code RelayMain [<option> ...] <port> <server host:port> <secret file>
 * [<server command> ...]}. With a command it also runs the server, and starts it again whenever it
 * ends other than normally: at once after {@code @restart} ({@link #RESTART_STATUS}), with growing
 * pauses after failures. A server that ends normally ({@code @shutdown}) ends the relay; a signal
 * to the relay disconnects everyone and stops both. A relay that runs the server creates a missing
 * secret file (mode 600), since both ends are its own.
 *
 * <p>Options ({@code --name=value}): {@code --max-clients}, {@code --max-waiting} (see {@link
 * Relay#limits}), {@code --notice-after} (seconds), and the relay's own lines, each sent with a
 * line ending: {@code --full-message}, {@code --busy-message}, {@code --waiting-message} (empty:
 * none; see {@link Relay#messages}).
 */
public final class RelayMain {

  /** The server's exit status that asks for a new one. */
  public static final int RESTART_STATUS = 75;

  private static final long LONGEST_PAUSE_SECONDS = 30;
  private static final long STOP_SECONDS = 60;
  private static final long DISCONNECT_MILLIS = 10_000;

  private RelayMain() {}

  // not a static field: main picks the configuration first
  private static Logger log() {
    return LoggerFactory.getLogger("jmush.relay");
  }

  public static void main(String[] args) throws IOException {
    if (System.getProperty("logback.configurationFile") == null) {
      System.setProperty("logback.configurationFile", "jmush-relay-logback.xml");
    }
    Map<String, String> options = new HashMap<>();
    int first = 0;
    while (first < args.length && args[first].startsWith("--")) {
      int eq = args[first].indexOf('=');
      if (eq < 0 || !OPTIONS.contains(args[first].substring(2, eq))) {
        usage("unknown option " + args[first]);
      }
      options.put(args[first].substring(2, eq), args[first].substring(eq + 1));
      first++;
    }
    args = Arrays.copyOfRange(args, first, args.length);
    if (args.length < 3) {
      usage(null);
    }
    // a server in another pod may come back with another address
    Security.setProperty("networkaddress.cache.ttl", "5");
    Security.setProperty("networkaddress.cache.negative.ttl", "1");
    Path secretFile = Path.of(args[2]);
    if (args.length > 3 && !Files.exists(secretFile)) {
      createSecret(secretFile);
    }
    Relay relay =
        new Relay(
            new InetSocketAddress(Integer.parseInt(args[0])),
            Endpoint.parse(args[1]),
            Handshake.readSecret(secretFile));
    configure(relay, options);
    log().atInfo().addKeyValue("port", relay.port()).log("listening");
    List<String> command = Arrays.asList(args).subList(3, args.length);
    Server server = new Server(relay, command);
    Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
    if (!command.isEmpty()) {
      Thread supervisor = new Thread(server::supervise, "supervisor");
      supervisor.setDaemon(true);
      supervisor.start();
    }
    relay.run();
  }

  private static final Set<String> OPTIONS =
      Set.of(
          "max-clients",
          "max-waiting",
          "notice-after",
          "full-message",
          "busy-message",
          "waiting-message");

  private static void usage(String problem) {
    if (problem != null) {
      System.err.println(problem);
    }
    System.err.println(
        "usage: RelayMain [--max-clients=N] [--max-waiting=N] [--notice-after=SECONDS]"
            + " [--full-message=TEXT] [--busy-message=TEXT] [--waiting-message=TEXT]"
            + " <port> <server host:port> <secret file> [<server command> ...]");
    System.exit(2);
  }

  private static void configure(Relay relay, Map<String, String> options) {
    relay.limits(
        Integer.parseInt(options.getOrDefault("max-clients", "4096")),
        Integer.parseInt(options.getOrDefault("max-waiting", "1024")));
    relay.messages(
        line(options.get("full-message"), Relay.FULL_MESSAGE),
        line(options.get("busy-message"), Relay.BUSY_MESSAGE),
        line(options.get("waiting-message"), Relay.WAITING_MESSAGE));
    relay.noticeAfter(
        TimeUnit.SECONDS.toMillis(Long.parseLong(options.getOrDefault("notice-after", "3"))));
  }

  /** An option's text as a line, or the default; empty stays empty. */
  private static String line(String text, String otherwise) {
    if (text == null) {
      return otherwise;
    }
    return text.isEmpty() ? "" : text + "\r\n";
  }

  /** A new random secret, readable only by its owner. */
  private static void createSecret(Path file) throws IOException {
    if (file.getParent() != null) {
      Files.createDirectories(file.getParent());
    }
    String secret = Handshake.nonce() + Handshake.nonce() + "\n";
    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }
    Files.writeString(file, secret, StandardCharsets.US_ASCII);
    log().atInfo().addKeyValue("file", file).log("created the relay's secret");
  }

  /** The server the relay runs, if it has a command for one. */
  private static final class Server {
    private final Relay relay;
    private final List<String> command;
    private Process running;
    private boolean stopped;

    Server(Relay relay, List<String> command) {
      this.relay = relay;
      this.command = command;
    }

    /** On a signal: first the clients, so the server sees them leave, then the server. */
    void stop() {
      Process process;
      synchronized (this) {
        stopped = true;
        process = running;
      }
      try {
        relay.disconnect(DISCONNECT_MILLIS);
        if (process != null) {
          process.destroy();
          process.waitFor(STOP_SECONDS, TimeUnit.SECONDS);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    private synchronized Process start() throws IOException {
      if (!stopped) {
        running = new ProcessBuilder(command).inheritIO().start();
        return running;
      }
      return null;
    }

    void supervise() {
      long pause = 1;
      try {
        while (true) {
          long started = System.nanoTime();
          Process process = start();
          if (process == null) {
            return;
          }
          int status = process.waitFor();
          if (status == 0) {
            break;
          }
          if (status == RESTART_STATUS) {
            pause = 1;
            continue;
          }
          if (System.nanoTime() - started > TimeUnit.MINUTES.toNanos(1)) {
            pause = 1;
          }
          log()
              .atWarn()
              .addKeyValue("status", status)
              .addKeyValue("pause", pause)
              .log("server ended, starting it again");
          TimeUnit.SECONDS.sleep(pause);
          pause = Math.min(pause * 2, LONGEST_PAUSE_SECONDS);
        }
      } catch (IOException e) {
        log().atError().setCause(e).log("can't start the server");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      relay.stop();
    }
  }
}
