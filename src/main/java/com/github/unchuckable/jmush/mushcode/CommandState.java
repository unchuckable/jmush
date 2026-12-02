package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.DbRef;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

/**
 * State shared by every evaluation within one command -- C's command-global {@code mudstate}
 * fields. A nested evaluation ({@code u()}, {@code map()}, ...) gets its own {@link
 * ExecutionContext} but the <em>same</em> {@code CommandState}, so a register set inside a {@code
 * u()} is visible to its caller, and an {@code ##} inside a {@code u()} called from {@code iter()}
 * sees the outer loop's element (as in C, where both live in {@code mudstate}).
 *
 * <p>Holds the {@code %q0}-{@code %q9} registers ({@code mudstate.global_regs}), the {@code iter()}
 * loop-frame stack ({@code mudstate.loop_token}/{@code loop_number}), and the function
 * invocation/recursion counters ({@code mudstate.func_invk_ctr}/{@code func_nest_lev}), which C
 * resets once per command in {@code process_command}.
 */
public final class CommandState {

  /**
   * {@code mudconf.func_invk_lim}/{@code func_nest_lim}: the most function calls one command may
   * make, and the deepest function-body nesting. Defaults are {@code conf.c}'s (oracle-verified);
   * configurable once the {@code netmush.conf} layer exists.
   */
  public record Limits(int invocations, int nesting) {
    public static final Limits DEFAULT = new Limits(2500, 50);
  }

  static final Value RECURSION_LIMIT_EXCEEDED = Value.of("#-1 FUNCTION RECURSION LIMIT EXCEEDED");
  static final Value INVOCATION_LIMIT_EXCEEDED = Value.of("#-1 FUNCTION INVOCATION LIMIT EXCEEDED");

  /** A message C would {@code notify()} to an object during the command (e.g. a failed match). */
  public record Notification(DbRef target, String message) {}

  private final List<Notification> notifications = new ArrayList<>();

  private final Limits limits;
  private Instant now;
  private int invocations;
  private int nesting;

  public CommandState() {
    this(Limits.DEFAULT);
  }

  public CommandState(Limits limits) {
    this.limits = limits;
  }

  /**
   * Enters a function dispatch, as {@code eval.c} does once a call's argument count checks out:
   * bumps both counters, then returns the error the call yields instead of running if the nesting
   * level or the invocation count has reached its limit (recursion checked first), else {@code
   * null}. Every call must be paired with {@link #exitFunction}, whether or not it ran.
   *
   * <p>Exceeding a limit doesn't abort anything: evaluation carries on, and each further dispatch
   * just fails the same way, so literal text, substitutions and partial loop output around it
   * survive (oracle-verified {@code before[iter(...)]after} keeps both words and {@code iter}'s
   * partial output).
   */
  public Value enterFunction() {
    nesting++;
    invocations++;
    if (nesting >= limits.nesting()) {
      return RECURSION_LIMIT_EXCEEDED;
    }
    if (invocations >= limits.invocations()) {
      return INVOCATION_LIMIT_EXCEEDED;
    }
    return null;
  }

  /**
   * Records a message for {@code target}, as C's {@code notify()} would send it -- e.g. {@code
   * match_thing}'s "I don't see that here." to the executor. There's no connection layer yet;
   * whoever runs the command decides what to do with them (the oracle harness shows the viewer's
   * before the result, as {@code think} does).
   */
  public void notify(DbRef target, String message) {
    notifications.add(new Notification(target, message));
  }

  /** Every notification so far, in order. */
  public List<Notification> notifications() {
    return Collections.unmodifiableList(notifications);
  }

  /** Leaves a dispatch entered with {@link #enterFunction}. */
  public void exitFunction() {
    nesting--;
  }

  /**
   * Whether the invocation count has reached its limit -- the extra loop condition C's looping
   * functions ({@code iter}, {@code map}, {@code fold}, ...) check before each iteration.
   */
  public boolean invocationLimitReached() {
    return invocations >= limits.invocations();
  }

  /**
   * The command's time ({@code mudstate.now}): read from {@code clock} the first time it's asked
   * for, then the same for the rest of the command, as C sets it once per command.
   */
  public Instant now(Clock clock) {
    if (now == null) {
      now = clock.instant();
    }
    return now;
  }

  /**
   * C's {@code mudstate.lock_nest_lev}: how many {@code @obj} lock indirections are being evaluated
   * right now, across every nested evaluation of this command.
   */
  private int lockNestLevel;

  /** Enters one more lock indirection; returns the new depth. */
  public int enterLock() {
    return ++lockNestLevel;
  }

  /** Leaves a lock indirection. */
  public void exitLock() {
    lockNestLevel--;
  }

  /** Number of {@code %q} registers modeled: the digit registers {@code %q0}-{@code %q9}. */
  public static final int REGISTER_COUNT = 10;

  /** Unset slots are {@code null}; {@link #getRegister} hides that as {@code ""}. */
  private final Value[] registers = new Value[REGISTER_COUNT];

  /**
   * Active {@code iter()} loop frames, innermost on top, pushed/popped around each loop. An empty
   * stack means "not currently in a loop," which is the runtime signal {@code LoopExpressions} (the
   * {@code ##}/{@code #@}/{@code #!} substitutions) use to fall back to literal text.
   */
  private final Deque<LoopFrame> loopStack = new ArrayDeque<>();

  /** Whether {@code index} names a modeled register, i.e. {@code 0 <= index < REGISTER_COUNT}. */
  public static boolean isValidRegister(long index) {
    return index >= 0 && index < REGISTER_COUNT;
  }

  /**
   * Returns register {@code %q<index>}, or {@code ""} if it was never set.
   *
   * @throws IndexOutOfBoundsException if {@code index} isn't {@link #isValidRegister valid}
   */
  public Value getRegister(int index) {
    Value value = registers[checkRegister(index)];
    return value != null ? value : Value.of("");
  }

  /**
   * Sets register {@code %q<index>}.
   *
   * @throws IndexOutOfBoundsException if {@code index} isn't {@link #isValidRegister valid}
   */
  public void setRegister(int index, Value value) {
    registers[checkRegister(index)] = value;
  }

  /**
   * The {@code %q} registers as they are now, for {@link #restoreRegisters} -- what {@code
   * ulocal()}, {@code localize()} and lock evaluation put back afterwards.
   */
  public Value[] saveRegisters() {
    return registers.clone();
  }

  /** Puts back registers from {@link #saveRegisters}. */
  public void restoreRegisters(Value[] saved) {
    System.arraycopy(saved, 0, registers, 0, REGISTER_COUNT);
  }

  private static int checkRegister(int index) {
    if (!isValidRegister(index)) {
      throw new IndexOutOfBoundsException("No such register: %q" + index);
    }
    return index;
  }

  public void pushLoop(Value token, long index) {
    loopStack.push(new LoopFrame(token, index));
  }

  public void popLoop() {
    loopStack.pop();
  }

  public LoopFrame peekLoop() {
    return loopStack.peek();
  }

  public int loopDepth() {
    return loopStack.size();
  }

  /**
   * One {@code iter()} frame: the current element ({@code ##}) and its 1-based index ({@code #@}).
   */
  public record LoopFrame(Value token, long index) {}

  /**
   * {@code switch()}/{@code switchall()} subjects, innermost on top: C's {@code
   * mudstate.switch_token} (read as {@code #$}) with {@code in_switch} as the depth.
   */
  private final Deque<Value> switchStack = new ArrayDeque<>();

  /** Enters a switch branch whose {@code #$} is {@code subject}. */
  public void pushSwitch(Value subject) {
    switchStack.push(subject);
  }

  public void popSwitch() {
    switchStack.pop();
  }

  /** The innermost switch subject, or {@code null} outside any switch. */
  public Value peekSwitch() {
    return switchStack.peek();
  }

  /** How many switches are active ({@code in_switch}). */
  public int switchDepth() {
    return switchStack.size();
  }
}
