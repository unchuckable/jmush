package com.github.unchuckable.jmush.mushcode;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * State shared by every evaluation within one command -- C's command-global {@code mudstate}
 * fields. A nested evaluation ({@code u()}, {@code map()}, ...) gets its own {@link
 * ExecutionContext} but the <em>same</em> {@code CommandState}, so a register set inside a {@code
 * u()} is visible to its caller, and an {@code ##} inside a {@code u()} called from {@code iter()}
 * sees the outer loop's element (as in C, where both live in {@code mudstate}).
 *
 * <p>Holds the {@code %q0}-{@code %q9} registers ({@code mudstate.global_regs}) and the {@code
 * iter()} loop-frame stack ({@code mudstate.loop_token}/{@code loop_number}). The per-command
 * function invocation/recursion counters will live here too.
 */
public final class CommandState {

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
}
