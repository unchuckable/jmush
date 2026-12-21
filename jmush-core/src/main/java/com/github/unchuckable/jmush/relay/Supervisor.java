package com.github.unchuckable.jmush.relay;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a server process and starts it again: at once after {@code @restart} ({@link
 * RelayMain#RESTART_STATUS}), after a pause that grows with each failure in a row (a server that
 * ran for a minute starts the count over). A server that ends normally ({@code @shutdown}) ends it.
 *
 * <p>{@code Supervisor [--give-up-after=N] <server command> ...} is the entry point of a server's
 * container: Kubernetes would delay every restart, {@code @restart} included, so restarts happen
 * here, and after N quick failures in a row (default 5) it gives up with the server's status and
 * leaves the rest to Kubernetes. {@link RelayMain} uses it, never giving up, to run its own server.
 *
 * <p>A signal to the supervisor reaches the server as the end of its standard input, a pipe from
 * the supervisor ({@link #SUPERVISED} tells the server to watch it): the server then hands its
 * sessions over or shuts down, as on a signal, and the supervisor ends without starting another.
 * Not a signal, since a container's security profile may forbid one process to signal another
 * (containerd under AppArmor on Ubuntu does); and a supervisor that dies leaves no server behind.
 */
public final class Supervisor {

  /** The environment variable that tells a server to stop at the end of its standard input. */
  public static final String SUPERVISED = "JMUSH_SUPERVISED";

  /** An unbounded count of failures. */
  public static final int NEVER = 0;

  private static final long LONGEST_PAUSE_SECONDS = 30;
  private static final long STOP_SECONDS = 60;
  private static final long SETTLED_NANOS = TimeUnit.MINUTES.toNanos(1);

  private final List<String> command;
  private final int giveUpAfter;
  private Process running;
  private boolean stopped;

  /** Runs {@code command}, giving up after {@code giveUpAfter} quick failures ({@link #NEVER}). */
  public Supervisor(List<String> command, int giveUpAfter) {
    this.command = List.copyOf(command);
    this.giveUpAfter = giveUpAfter;
  }

  // not a static field: main picks the configuration first
  private static Logger log() {
    return LoggerFactory.getLogger("jmush.supervisor");
  }

  public static void main(String[] args) throws IOException {
    if (System.getProperty("logback.configurationFile") == null) {
      System.setProperty("logback.configurationFile", "jmush-relay-logback.xml");
    }
    int giveUpAfter = 5;
    int first = 0;
    if (args.length > 0 && args[0].startsWith("--give-up-after=")) {
      giveUpAfter = Integer.parseInt(args[0].substring("--give-up-after=".length()));
      first = 1;
    }
    if (args.length <= first) {
      System.err.println("usage: Supervisor [--give-up-after=N] <server command> ...");
      System.exit(2);
    }
    Supervisor supervisor =
        new Supervisor(Arrays.asList(args).subList(first, args.length), giveUpAfter);
    Runtime.getRuntime().addShutdownHook(new Thread(supervisor::stop));
    int status = supervisor.run();
    if (!supervisor.isStopped()) {
      System.exit(status);
    }
  }

  /**
   * Runs the server until it ends normally, the supervisor gives up or is {@link #stop stopped};
   * returns the server's last status (or 1 if it couldn't start).
   */
  public int run() {
    long pause = 1;
    int failures = 0;
    try {
      while (true) {
        long started = System.nanoTime();
        Process process = start();
        if (process == null) {
          return 0;
        }
        int status = process.waitFor();
        if (status == 0 || isStopped()) {
          return status;
        }
        if (status == RelayMain.RESTART_STATUS) {
          pause = 1;
          failures = 0;
          continue;
        }
        if (System.nanoTime() - started > SETTLED_NANOS) {
          pause = 1;
          failures = 0;
        }
        failures++;
        if (giveUpAfter != NEVER && failures >= giveUpAfter) {
          log().atError().addKeyValue("status", status).log("server keeps failing, giving up");
          return status;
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
      return 1;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 1;
    }
  }

  /** Tells the server to stop (closes its input) and waits for it; no new one starts. */
  public void stop() {
    Process process;
    synchronized (this) {
      stopped = true;
      process = running;
    }
    if (process == null) {
      return;
    }
    try {
      process.getOutputStream().close();
      if (!process.waitFor(STOP_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    } catch (IOException e) {
      process.destroyForcibly();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  public synchronized boolean isStopped() {
    return stopped;
  }

  private synchronized Process start() throws IOException {
    if (stopped) {
      return null;
    }
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .redirectError(ProcessBuilder.Redirect.INHERIT);
    builder.environment().put(SUPERVISED, "1");
    running = builder.start();
    return running;
  }
}
