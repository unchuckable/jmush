package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.List;

/** Queueing commands: {@code cque.c}'s {@code wait_que} with {@code setup_que}'s checks. */
public final class Queue {

  private Queue() {
    // static helpers, do not instantiate
  }

  /**
   * {@code wait_que} without a delay or semaphore: {@code command} runs as soon as its turn comes.
   */
  public static void add(
      ExecutionContext ctx,
      MushObject player,
      MushObject cause,
      String command,
      List<String> args,
      String[] registers) {
    waitQue(ctx, player, cause, 0, null, null, command, args, registers);
  }

  /**
   * {@code wait_que(player, cause, wait, sem, attr, command, args, regs)}: queues {@code command}
   * for {@code player} -- unless it's HALTED, its owner can't pay {@code wait_cost} (now and then a
   * penny more, {@code machine_command_cost}), or the owner has too many entries queued (then all
   * of the owner's are halted and {@code player} too). {@code semaphore} {@code null} is NOTHING;
   * {@code attribute} the semaphore attribute.
   */
  public static void waitQue(
      ExecutionContext ctx,
      MushObject player,
      MushObject cause,
      int wait,
      MushObject semaphore,
      AttributeDefinition attribute,
      String command,
      List<String> args,
      String[] registers) {
    Database db = ctx.database();
    if (!db.isEnabled(ControlFlag.INTERPRET) || player.hasFlag(Flag.HALTED)) {
      return;
    }
    MushObject owner = db.get(player.getOwner());
    int cost = db.config().waitCost();
    int machine = db.config().machineCommandCost();
    if (cost != 0 && machine > 0 && db.random().nextInt(machine) == 0) {
      cost++;
    }
    if (!Money.payFor(db, player, cost)) {
      if (owner != null) {
        Notify.notify(ctx, owner, "Not enough money to queue command.");
      }
      return;
    }
    CommandQueue queue = db.queue();
    if (queue.adjustCount(db, player.getOwner(), 1) > CommandQueue.queueMax(db, owner)) {
      if (owner != null) {
        Notify.notify(ctx, owner, "Run away objects: too many commands queued.  Halted.");
      }
      queue.halt(db, player.getOwner(), DbRef.NOTHING);
      player.addFlag(Flag.HALTED);
      return;
    }
    CommandQueue.Entry entry =
        new CommandQueue.Entry(player.getDbRef(), cause.getDbRef(), command, args, registers);
    // what a request's command queues runs for the request too
    entry.setRequest(ctx.command().request());
    queue.add(
        db,
        entry,
        db.clock().instant().getEpochSecond(),
        wait,
        semaphore == null ? DbRef.NOTHING : semaphore.getDbRef(),
        attribute);
  }
}
