package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.Security;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a {@link Relay}: {@code RelayMain <port> <server host:port> <secret file> [<server command>
 * ...]}. With a command it also runs the server, and starts it again whenever it ends other than
 * normally: at once after {@code @restart} ({@link #RESTART_STATUS}), with growing pauses after
 * failures. A server that ends normally ({@code @shutdown}) ends the relay; a signal to the relay
 * disconnects everyone and stops both.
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
    if (args.length < 3) {
      System.err.println(
          "usage: RelayMain <port> <server host:port> <secret file> [<server command> ...]");
      System.exit(2);
    }
    // a server in another pod may come back with another address
    Security.setProperty("networkaddress.cache.ttl", "5");
    Security.setProperty("networkaddress.cache.negative.ttl", "1");
    Relay relay =
        new Relay(
            new InetSocketAddress(Integer.parseInt(args[0])),
            Endpoint.parse(args[1]),
            Handshake.readSecret(Path.of(args[2])));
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
