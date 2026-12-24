package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the command queue: {@code do_top} through a {@link CommandProcessor}. Its time-keeping half
 * ({@code do_second}, {@code que_next}) is {@link CommandQueue}'s.
 */
public final class QueueRunner {

  private final CommandProcessor processor;

  public QueueRunner(CommandProcessor processor) {
    this.processor = processor;
  }

  /** {@code do_top(n)}. */
  public int runTop(int n) {
    return runTop(n, null);
  }

  /**
   * {@code do_top(n)}: runs up to {@code n} player-queue entries -- each, unless halted, refunds
   * its {@code wait_cost} and, unless its player is HALTED, runs its {@code ;}-separated commands
   * with its registers (shared from one command to the next); then empties the shared registers.
   * Each command's context goes to {@code ran} if given. Returns how many entries it took.
   */
  public int runTop(int n, List<ExecutionContext> ran) {
    Database db = processor.database();
    if (!db.isEnabled(ControlFlag.DEQUEUEING)) {
      return 0;
    }
    CommandQueue queue = db.queue();
    int count = 0;
    for (; count < n && queue.hasTop(); count++) {
      CommandQueue.Entry entry = queue.top();
      MushObject player = db.get(entry.player());
      if (player != null && !player.hasFlag(Flag.GOING)) {
        Money.giveTo(db, player, db.config().waitCost());
        queue.adjustCount(db, player.getOwner(), -1);
        entry.clearPlayer();
        if (!player.hasFlag(Flag.HALTED)) {
          queue.beginSlot();
          queue.setRegisters(entry.registers());
          MushObject cause = db.get(entry.cause());
          List<Value> args = new ArrayList<>(entry.args().size());
          for (String arg : entry.args()) {
            args.add(Value.of(arg == null ? "" : arg));
          }
          ParseTo cursor = new ParseTo(entry.command(), db.config().spaceCompress());
          long begin = System.nanoTime();
          // C stops when the queue's head changes under it (a nested do_top)
          while (!cursor.done() && queue.top() == entry) {
            String command = cursor.next(';', 0);
            if (command == null || command.isEmpty()) {
              continue;
            }
            MushObject enactor = cause == null ? player : cause;
            // cmd;|cmd: each piped command's output is the next one's %|
            String piped = "";
            int pipes = 0;
            while (queue.top() == entry
                && pipes < db.config().notifyRecursionLimit()
                && cursor.skip('|')) {
              pipes++;
              ExecutionContext ctx =
                  processor.process(
                      player, enactor, false, command, args, piped, true, entry.request());
              if (ran != null) {
                ran.add(ctx);
              }
              piped = ctx.command().pipeOutput();
              command = cursor.next(';', 0);
            }
            if (queue.top() != entry) {
              break;
            }
            if (command == null) {
              continue; // C hands process_command a NULL, which does nothing
            }
            ExecutionContext ctx =
                processor.process(
                    player, enactor, false, command, args, piped, false, entry.request());
            if (ran != null) {
              ran.add(ctx);
            }
          }
          // Time_Used: the wall time its queued commands took (@timecheck)
          db.addTimeUsed(player.getDbRef(), System.nanoTime() - begin);
        }
      }
      queue.removeTop();
    }
    queue.clearRegisters();
    return count;
  }
}
