package com.github.unchuckable.jmush.model;

/**
 * A request run through the command queue on a player's behalf (the HTTP API, DESIGN.md): the
 * commands it queues, and every entry queued while one of them runs, carry it; what those commands
 * tell {@link #player} is captured here instead of delivered (see {@code CommandState.notify});
 * when no entry carries it any more the request is complete ({@link #completed}). Counted by the
 * queue as entries are added, run and dropped -- never by scanning it. Only the game thread touches
 * it.
 *
 * <p>A request closed early ({@link #close}, a timeout) captures nothing more, and the entries
 * still carrying it behave as if they had none.
 */
public class RequestContext {

  private final DbRef player;
  private final int outputLimit;
  private final StringBuilder output = new StringBuilder();
  private boolean outputCut;
  private int pending;
  private boolean open = true;

  /**
   * @param player whose messages are captured
   * @param outputLimit the most characters captured; past it the rest is left out ({@link
   *     #outputCut})
   */
  public RequestContext(DbRef player, int outputLimit) {
    this.player = player;
    this.outputLimit = outputLimit;
  }

  public DbRef player() {
    return player;
  }

  /** Whether it still runs: neither complete nor closed. */
  public boolean isOpen() {
    return open;
  }

  /** How many queue entries carry it. */
  public int pending() {
    return pending;
  }

  /** The queue took an entry carrying it. */
  public void entryQueued() {
    pending++;
  }

  /** An entry carrying it ran or was dropped; with none left, the request is complete. */
  public void entryDone() {
    if (pending > 0 && --pending == 0) {
      finish();
    }
  }

  /** A message to {@link #player}: one line of the captured output. */
  public void capture(String message) {
    if (outputCut) {
      return;
    }
    if (output.length() + message.length() + 2 > outputLimit) {
      outputCut = true;
      return;
    }
    output.append(message).append("\r\n");
  }

  /** What was captured: each message followed by CRLF. */
  public String output() {
    return output.toString();
  }

  /** Whether output was left out for passing the limit. */
  public boolean outputCut() {
    return outputCut;
  }

  /** Completes it, if still open: {@link #completed} with what was captured. */
  public final void finish() {
    if (open) {
      open = false;
      completed(output.toString());
    }
  }

  /** Ends it without completing it (it timed out). */
  public void close() {
    open = false;
  }

  /** Called once, on the game thread, when the request completes. */
  protected void completed(String output) {}
}
