package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CNumbers;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * {@code cque.c}'s queues: the player queue (entries a player caused), the object queue (entries an
 * object caused, moved onto the player queue once a second), the wait queue (by due time) and the
 * semaphore queue (in arrival order, some with a timeout); plus each player's count of queued
 * entries ({@code a_Queue}) and the {@code %q} registers commands share between queue runs ({@code
 * mudstate.global_regs}). Runtime state, never saved. Running entries is the command layer's job
 * ({@code command.QueueRunner}); queueing with its checks is {@code mushcode.Queue}.
 */
public final class CommandQueue {

  /** {@code NUM_ENV_VARS}: the most arguments an entry keeps. */
  public static final int MAX_ARGS = 10;

  /** {@code MAX_GLOBAL_REGS}. */
  public static final int REGISTER_COUNT = 10;

  /** One queued command list ({@code BQUE}). */
  public static final class Entry {
    private DbRef player;
    private final DbRef cause;
    private DbRef semaphore = DbRef.NOTHING;
    private AttributeDefinition attribute;
    private long waitUntil;

    /** Arrival order in the wait queue: entries due at the same second run first-come first. */
    private long sequence;

    private final String command;
    private final List<String> args;
    private final String[] registers;

    /** The request it runs for, or {@code null}. */
    private RequestContext request;

    /**
     * @param player who runs the commands
     * @param cause who caused them ({@code %#})
     * @param command the {@code ;}-separated command list
     * @param args {@code %0}-{@code %9} (at most {@link #MAX_ARGS})
     * @param registers the {@code %q} registers when it was queued
     */
    public Entry(DbRef player, DbRef cause, String command, List<String> args, String[] registers) {
      this.player = player;
      this.cause = cause;
      this.command = command;
      // null: an argument C holds as NULL (an empty wildcard match), skipped by @ps/long
      this.args =
          Collections.unmodifiableList(
              new ArrayList<>(args.size() > MAX_ARGS ? args.subList(0, MAX_ARGS) : args));
      this.registers = registers.clone();
    }

    /** Who runs it; NOTHING once halted (or taken to run). */
    public DbRef player() {
      return player;
    }

    public DbRef cause() {
      return cause;
    }

    /** The semaphore it waits on, or NOTHING. */
    public DbRef semaphore() {
      return semaphore;
    }

    /** The semaphore attribute ({@code null}: none). */
    public AttributeDefinition attribute() {
      return attribute;
    }

    /** When it's due, in epoch seconds; 0 for no time. */
    public long waitUntil() {
      return waitUntil;
    }

    public String command() {
      return command;
    }

    public List<String> args() {
      return args;
    }

    /** The {@code %q} registers it runs with. */
    public String[] registers() {
      return registers.clone();
    }

    /** The request it runs for, if still open; else {@code null}. */
    public RequestContext request() {
      return request != null && request.isOpen() ? request : null;
    }

    /** Makes it run for {@code request} ({@code null}: none). */
    public void setRequest(RequestContext request) {
      this.request = request;
    }

    /** Takes it away from its player: halted, or about to run. */
    public void clearPlayer() {
      player = DbRef.NOTHING;
    }
  }

  private final ArrayDeque<Entry> playerQueue = new ArrayDeque<>();
  private final ArrayDeque<Entry> objectQueue = new ArrayDeque<>();

  /** Soonest due first; entries due at the same second in arrival order, as C inserts them. */
  private static final Comparator<Entry> BY_DUE_TIME =
      Comparator.comparingLong((Entry e) -> e.waitUntil).thenComparingLong(e -> e.sequence);

  private final PriorityQueue<Entry> waitQueue = new PriorityQueue<>(BY_DUE_TIME);
  private long nextSequence;

  private final List<Entry> semaphoreQueue = new ArrayList<>();
  private final Map<DbRef, Integer> counts = new HashMap<>();
  private long slot;

  /** A queue entry or a typed line begins: what has a budget per slot starts over. */
  public void beginSlot() {
    slot++;
  }

  /** Numbers the queue entry or typed line running now. */
  public long slot() {
    return slot;
  }

  private final String[] registers = emptyRegisters();

  /** Ten empty register texts. */
  public static String[] emptyRegisters() {
    String[] texts = new String[REGISTER_COUNT];
    Arrays.fill(texts, "");
    return texts;
  }

  /**
   * The rest of {@code wait_que}, after {@code setup_que}: with a semaphore onto the semaphore
   * queue, else with a wait onto the wait queue (after those due no later), else {@code give_que}.
   */
  public void add(
      Database db,
      Entry entry,
      long now,
      int wait,
      DbRef semaphore,
      AttributeDefinition attribute) {
    if (entry.request != null) {
      if (entry.request.isOpen()) {
        entry.request.entryQueued();
      } else {
        entry.request = null;
      }
    }
    if (wait != 0) {
      entry.waitUntil = now + wait;
    }
    entry.semaphore = semaphore;
    entry.attribute = attribute;
    if (semaphore.equals(DbRef.NOTHING)) {
      if (wait <= 0) {
        give(db, entry);
      } else {
        entry.sequence = nextSequence++;
        waitQueue.add(entry);
      }
    } else {
      semaphoreQueue.add(entry);
    }
  }

  /** {@code give_que}: onto the player queue if a player caused it, else the object queue. */
  private void give(Database db, Entry entry) {
    entry.waitUntil = 0;
    MushObject cause = db.get(entry.cause);
    if (cause != null && cause.getType() == ObjectType.PLAYER) {
      playerQueue.addLast(entry);
    } else {
      objectQueue.addLast(entry);
    }
  }

  /** What {@link #notify} does with a semaphore's waiting entries ({@code nfy_que}'s key). */
  public enum NotifyMode {
    /** {@code NFY_NFY}: release the first {@code count} waiting entries. */
    FIRST,
    /** {@code NFY_NFYALL}: release every waiting entry. */
    ALL,
    /** {@code NFY_DRAIN}: discard every waiting entry. */
    DRAIN
  }

  /**
   * {@code nfy_que}: if {@code semaphore}'s own {@code attribute} counts waiters, releases (or with
   * {@link NotifyMode#DRAIN} discards, refunding) the entries waiting on it there -- the first
   * {@code count} for {@link NotifyMode#FIRST}, else all; then counts it down by {@code count}
   * ({@code FIRST}, even below zero, so later waits run at once) or clears it. Returns how many.
   * Released entries keep their semaphore, which {@code @ps} shows.
   */
  public int notify(
      Database db,
      MushObject player,
      MushObject semaphore,
      AttributeDefinition attribute,
      NotifyMode mode,
      int count) {
    AttributeValue current = semaphore.getAttribute(attribute);
    int released = 0;
    if (CNumbers.atoi(current == null ? "" : current.text()) > 0) {
      for (Iterator<Entry> it = semaphoreQueue.iterator(); it.hasNext(); ) {
        Entry entry = it.next();
        if (entry.semaphore.equals(semaphore.getDbRef()) && entry.attribute == attribute) {
          released++;
          it.remove();
          if (mode != NotifyMode.DRAIN) {
            give(db, entry);
          } else {
            refund(db, entry);
            done(entry);
          }
        }
        if (mode == NotifyMode.FIRST && released >= count) {
          break;
        }
      }
    }
    if (mode == NotifyMode.FIRST) {
      addTo(db, player, semaphore, -count, attribute);
    } else {
      semaphore.setAttribute(attribute, AttributeValue.of("")); // atr_clr
    }
    return released;
  }

  /**
   * {@code nfy_que(..., sem, 0, NFY_DRAIN, 0)}, as {@code destroy_obj} calls it: discards
   * (refunding) every entry waiting on {@code semaphore}, whatever its attribute; how many.
   */
  public int drainAll(Database db, DbRef semaphore) {
    int drained = 0;
    for (Iterator<Entry> it = semaphoreQueue.iterator(); it.hasNext(); ) {
      Entry entry = it.next();
      if (entry.semaphore.equals(semaphore)) {
        drained++;
        it.remove();
        refund(db, entry);
        done(entry);
      }
    }
    return drained;
  }

  /** An entry ran or was dropped: one less for its request. */
  private static void done(Entry entry) {
    if (entry != null && entry.request != null) {
      entry.request.entryDone();
    }
  }

  /** A discarded entry: its {@code wait_cost} back to its player, and one off the owner's count. */
  private void refund(Database db, Entry entry) {
    MushObject who = db.get(entry.player);
    if (who != null) {
      Money.giveTo(db, who, db.config().waitCost());
      adjustCount(db, who.getOwner(), -1);
    }
  }

  /** Whether the object queue has an entry (waiting for the next second). */
  public boolean hasObjectEntries() {
    return !objectQueue.isEmpty();
  }

  /**
   * When the next wait or timed semaphore entry is due (epoch seconds), or {@link Long#MAX_VALUE}
   * if none is.
   */
  public long nextDue() {
    long due = Long.MAX_VALUE;
    if (!waitQueue.isEmpty()) {
      due = waitQueue.peek().waitUntil;
    }
    for (Entry entry : semaphoreQueue) {
      if (entry.waitUntil != 0) {
        due = Math.min(due, entry.waitUntil);
      }
    }
    return due;
  }

  /** {@code test_top}: whether the player queue has an entry. */
  public boolean hasTop() {
    return !playerQueue.isEmpty();
  }

  /** The player queue's first entry (it stays there while it runs), or {@code null}. */
  public Entry top() {
    return playerQueue.peekFirst();
  }

  /** Removes the player queue's first entry, after it ran. */
  public void removeTop() {
    done(playerQueue.pollFirst());
  }

  /**
   * {@code do_second}: the object queue moves onto the player queue; the first due wait (only one
   * per second, as in C) and every timed-out semaphore wait (whose count goes down again) follow.
   */
  public void second(Database db, long now) {
    if (!db.isEnabled(ControlFlag.DEQUEUEING)) {
      return;
    }
    playerQueue.addAll(objectQueue);
    objectQueue.clear();
    // C's loop follows the released entry's link after give_que has cleared it: one wait entry
    // per second, however many are due (oracle-verified)
    if (!waitQueue.isEmpty() && waitQueue.peek().waitUntil <= now) {
      give(db, waitQueue.poll());
    }
    for (Iterator<Entry> it = semaphoreQueue.iterator(); it.hasNext(); ) {
      Entry entry = it.next();
      if (entry.waitUntil == 0 || entry.waitUntil > now) {
        continue;
      }
      it.remove();
      MushObject semaphore = db.get(entry.semaphore);
      if (semaphore != null) {
        addTo(
            db,
            db.get(entry.player),
            semaphore,
            -1,
            entry.attribute != null ? entry.attribute : BuiltinAttributes.SEMAPHORE);
      }
      entry.semaphore = DbRef.NOTHING;
      give(db, entry);
    }
  }

  /**
   * {@code do_queue}'s {@code QUEUE_WARP} part: every wait entry's due time becomes {@code
   * -seconds} (C sets it, not moves it: whatever the amount, all are due -- and {@link #second}
   * still releases one per second, in the order they were due); every timed semaphore wait moves
   * {@code seconds} earlier, to {@code -1} if that reaches the epoch.
   */
  public void warp(int seconds) {
    List<Entry> waits = new ArrayList<>(waitQueue.size());
    while (!waitQueue.isEmpty()) {
      waits.add(waitQueue.poll());
    }
    for (Entry entry : waits) {
      entry.waitUntil = -(long) seconds;
      entry.sequence = nextSequence++;
      waitQueue.add(entry);
    }
    for (Entry entry : semaphoreQueue) {
      if (entry.waitUntil > 0) {
        entry.waitUntil -= seconds;
        if (entry.waitUntil <= 0) {
          entry.waitUntil = -1;
        }
      }
    }
  }

  /**
   * {@code que_next}: seconds until something is due -- 0 with the player queue busy, 1 with the
   * object queue busy or something due within 2 seconds, else the soonest less one (at most 999).
   */
  public int nextTimeout(long now) {
    if (hasTop()) {
      return 0;
    }
    if (!objectQueue.isEmpty()) {
      return 1;
    }
    long min = 1000;
    if (!waitQueue.isEmpty()) {
      long left = waitQueue.peek().waitUntil - now; // the soonest decides
      if (left <= 2) {
        return 1;
      }
      min = Math.min(min, left);
    }
    for (Entry entry : semaphoreQueue) {
      if (entry.waitUntil == 0) {
        continue;
      }
      long left = entry.waitUntil - now;
      if (left <= 2) {
        return 1;
      }
      min = Math.min(min, left);
    }
    return (int) min - 1;
  }

  /**
   * {@code add_to}: adds {@code amount} to the number in {@code thing}'s {@code attribute} (kept
   * empty at 0), written as {@code doer}'s owner's with its flags; the new count.
   */
  public static int addTo(
      Database db, MushObject doer, MushObject thing, int amount, AttributeDefinition attribute) {
    AttributeValue old = thing.getAttribute(attribute);
    int count = CNumbers.atoi(old == null ? "" : old.text()) + amount;
    // atr_add(thing, attribute, text, Owner(doer), flags): atr_encode's owner rule
    AttributeValue.Builder value =
        AttributeValue.builder()
            .text(count == 0 ? "" : Integer.toString(count))
            .setterOwner(doer != null ? doer.getOwner() : thing.getOwner())
            .objectOwner(thing.getOwner());
    if (old != null) {
      value.flags(old.flags());
    }
    thing.setAttribute(attribute, value.build());
    return count;
  }

  /**
   * {@code que_want}: whether {@code entry} belongs to {@code ownerTarget} (unless NOTHING) and is
   * {@code objectTarget}'s (unless NOTHING). A halted entry belongs to no one.
   */
  private static boolean wanted(Database db, Entry entry, DbRef ownerTarget, DbRef objectTarget) {
    MushObject player = db.get(entry.player);
    if (!ownerTarget.equals(DbRef.NOTHING)
        && (player == null || !ownerTarget.equals(player.getOwner()))) {
      return false;
    }
    return objectTarget.equals(DbRef.NOTHING) || objectTarget.equals(entry.player);
  }

  /**
   * {@code halt_que}: drops the entries of {@code ownerTarget}'s objects or of {@code objectTarget}
   * (both NOTHING: every entry) -- marked in the player and object queues, removed from the others
   * -- and refunds the {@code wait_cost} each would have given back; how many.
   */
  public int halt(Database db, DbRef ownerTarget, DbRef objectTarget) {
    boolean all = ownerTarget.equals(DbRef.NOTHING) && objectTarget.equals(DbRef.NOTHING);
    Map<DbRef, Integer> perOwner = new HashMap<>();
    int halted = 0;
    for (ArrayDeque<Entry> queue : List.of(playerQueue, objectQueue)) {
      for (Entry entry : queue) {
        if (wanted(db, entry, ownerTarget, objectTarget)) {
          halted++;
          countOwner(db, perOwner, entry);
          entry.clearPlayer();
        }
      }
    }
    for (Iterator<Entry> it = waitQueue.iterator(); it.hasNext(); ) {
      Entry entry = it.next();
      if (wanted(db, entry, ownerTarget, objectTarget)) {
        halted++;
        countOwner(db, perOwner, entry);
        it.remove();
        done(entry);
      }
    }
    for (Iterator<Entry> it = semaphoreQueue.iterator(); it.hasNext(); ) {
      Entry entry = it.next();
      if (wanted(db, entry, ownerTarget, objectTarget)) {
        halted++;
        countOwner(db, perOwner, entry);
        it.remove();
        done(entry);
        MushObject semaphore = db.get(entry.semaphore);
        if (semaphore != null && entry.attribute != null) {
          addTo(db, db.get(ownerTarget), semaphore, -1, entry.attribute);
        }
      }
    }
    int cost = db.config().waitCost();
    if (all) {
      for (Map.Entry<DbRef, Integer> owner : perOwner.entrySet()) {
        MushObject who = db.get(owner.getKey());
        if (who != null) {
          Money.giveTo(db, who, cost * owner.getValue());
          counts.remove(owner.getKey());
        }
      }
      return halted;
    }
    DbRef payee = ownerTarget;
    if (payee.equals(DbRef.NOTHING)) {
      MushObject object = db.get(objectTarget);
      payee = object == null ? DbRef.NOTHING : object.getOwner();
    }
    MushObject who = db.get(payee);
    if (who != null) {
      Money.giveTo(db, who, cost * halted);
    }
    if (objectTarget.equals(DbRef.NOTHING)) {
      setCount(db, payee, 0);
    } else {
      adjustCount(db, payee, -halted);
    }
    return halted;
  }

  private static void countOwner(Database db, Map<DbRef, Integer> perOwner, Entry entry) {
    MushObject player = db.get(entry.player);
    if (player != null) {
      perOwner.merge(player.getOwner(), 1, Integer::sum);
    }
  }

  /**
   * {@code a_Queue}: adds {@code delta} to {@code owner}'s count of queued entries and returns it
   * (only players keep one: 0 for anything else).
   */
  public int adjustCount(Database db, DbRef owner, int delta) {
    MushObject who = db.get(owner);
    if (who == null || who.getType() != ObjectType.PLAYER) {
      return 0;
    }
    return counts.merge(owner, delta, Integer::sum);
  }

  /** {@code s_Queue}. */
  public void setCount(Database db, DbRef owner, int value) {
    MushObject who = db.get(owner);
    if (who != null && who.getType() == ObjectType.PLAYER) {
      counts.put(owner, value);
    }
  }

  /**
   * {@code QueueMax}: how many entries {@code owner}'s objects may have queued -- its {@code
   * QueueMax} attribute, else {@code player_queue_limit}, for a wizard at least the database size;
   * 0 for a non-player. As in C, a {@code QueueMax} somebody else set (or one with attribute flags)
   * counts as 0, so nothing can be queued: {@code pcache_reload1} reads it with its owner prefix.
   */
  public static int queueMax(Database db, MushObject owner) {
    if (owner == null || owner.getType() != ObjectType.PLAYER) {
      return 0;
    }
    AttributeValue max = owner.getAttribute(BuiltinAttributes.QUEUEMAX);
    int limit;
    if (max != null && !max.text().isEmpty()) {
      // C reads the stored text: one with a recorded owner or flags starts with its marker, so 0
      limit = max.owner() != null || !max.flags().isEmpty() ? 0 : CNumbers.atoi(max.text());
    } else if (!AttributeAccess.isWizard(db, owner)) {
      limit = db.config().playerQueueLimit();
    } else {
      limit = -1;
    }
    if (limit >= 0) {
      return limit;
    }
    return Math.max(db.top() + 1, db.config().playerQueueLimit());
  }

  /** The player queue, first first. */
  public List<Entry> playerQueue() {
    return List.copyOf(playerQueue);
  }

  /** The object queue, first first. */
  public List<Entry> objectQueue() {
    return List.copyOf(objectQueue);
  }

  /** The wait queue, soonest first. */
  public List<Entry> waitQueue() {
    List<Entry> entries = new ArrayList<>(waitQueue); // heap order
    entries.sort(BY_DUE_TIME);
    return Collections.unmodifiableList(entries);
  }

  /** The semaphore queue, in arrival order. */
  public List<Entry> semaphoreQueue() {
    return Collections.unmodifiableList(new ArrayList<>(semaphoreQueue));
  }

  /** The shared {@code %q} registers ({@code mudstate.global_regs}). */
  public String[] registers() {
    return registers.clone();
  }

  /** Sets the shared {@code %q} registers. */
  public void setRegisters(String[] texts) {
    for (int i = 0; i < REGISTER_COUNT; i++) {
      registers[i] = texts != null && i < texts.length && texts[i] != null ? texts[i] : "";
    }
  }

  /** Empties the shared registers, as {@code do_top} does when it's done. */
  public void clearRegisters() {
    Arrays.fill(registers, "");
  }
}
