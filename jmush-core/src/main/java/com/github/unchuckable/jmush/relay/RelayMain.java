package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a {@link Relay}: {@code RelayMain <port> <server socket> [<server command> ...]}. With a
 * command it also runs the server, and starts it again whenever it ends other than normally: at
 * once after {@code @restart} ({@link #RESTART_STATUS}), with growing pauses after failures. A
 * server that ends normally ({@code @shutdown}) ends the relay; a signal to the relay stops both.
 */
public final class RelayMain {

  /** The server's exit status that asks for a new one. */
  public static final int RESTART_STATUS = 75;

  private static final long LONGEST_PAUSE_SECONDS = 30;
  private static final long STOP_SECONDS = 60;

  private RelayMain() {}

  public static void main(String[] args) throws IOException {
    if (args.length < 2) {
      System.err.println("usage: RelayMain <port> <server socket> [<server command> ...]");
      System.exit(2);
    }
    Relay relay = new Relay(new InetSocketAddress(Integer.parseInt(args[0])), Path.of(args[1]));
    System.err.println("relay: listening on port " + relay.port());
    List<String> command = Arrays.asList(args).subList(2, args.length);
    if (!command.isEmpty()) {
      Thread supervisor = new Thread(() -> supervise(relay, command), "supervisor");
      supervisor.setDaemon(true);
      supervisor.start();
    }
    relay.run();
  }

  private static void supervise(Relay relay, List<String> command) {
    Process[] running = new Process[1];
    boolean[] stopped = new boolean[1];
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  Process process;
                  synchronized (running) {
                    stopped[0] = true;
                    process = running[0];
                  }
                  if (process != null) {
                    process.destroy();
                    try {
                      process.waitFor(STOP_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                  }
                }));
    long pause = 1;
    try {
      while (true) {
        long started = System.nanoTime();
        Process process;
        synchronized (running) {
          if (stopped[0]) {
            return;
          }
          process = new ProcessBuilder(command).inheritIO().start();
          running[0] = process;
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
        System.err.println(
            "relay: server ended with status " + status + ", starting it again in " + pause + " s");
        TimeUnit.SECONDS.sleep(pause);
        pause = Math.min(pause * 2, LONGEST_PAUSE_SECONDS);
      }
    } catch (IOException e) {
      System.err.println("relay: can't start the server: " + e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    relay.stop();
  }
}
