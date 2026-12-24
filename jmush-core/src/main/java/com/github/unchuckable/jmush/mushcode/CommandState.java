package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.RequestContext;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 *
 * <p>With a {@link Sink} (a running server), notifications go straight to it. Without one (tests,
 * the oracle harness) they are held here per target up to {@code output_limit} bytes, as C's
 * connection output queue holds them ({@code netcommon.c}'s {@code queue_write}): past that, the
 * oldest are dropped -- what a C client sees when it reads nothing while the command runs.
 */
public final class CommandState {

  /**
   * {@code mudconf.func_invk_lim}/{@code func_nest_lim}: the most function calls one command may
   * make, and the deepest function-body nesting. {@link #DEFAULT} is {@code conf.c}'s
   * (oracle-verified); a command takes them from its config ({@link ExecutionContext.Builder}).
   */
  public record Limits(int invocations, int nesting) {
    public static final Limits DEFAULT = new Limits(2500, 50);
  }

  static final Value RECURSION_LIMIT_EXCEEDED = Value.of("#-1 FUNCTION RECURSION LIMIT EXCEEDED");
  static final Value INVOCATION_LIMIT_EXCEEDED = Value.of("#-1 FUNCTION INVOCATION LIMIT EXCEEDED");

  /** Number of {@code %q} registers modeled: the digit registers {@code %q0}-{@code %q9}. */
  public static final int REGISTER_COUNT = CommandQueue.REGISTER_COUNT;

  /** {@code output_limit}'s default ({@code conf.c}): bytes queued per connection. */
  public static final int DEFAULT_OUTPUT_LIMIT = 16384;

  /** A message C would {@code notify()} to an object during the command (e.g. a failed match). */
  public record Notification(DbRef target, String message) {}

  /**
   * One {@code iter()} frame: the current element ({@code ##}) and its 1-based index ({@code #@}).
   */
  public record LoopFrame(Value token, long index) {}

  /**
   * The {@code %q} registers at one moment ({@link #saveRegisters}), opaque: only {@link
   * #restoreRegisters} reads it.
   */
  public static final class RegisterSnapshot {
    private final Value[] values;

    private RegisterSnapshot(Value[] values) {
      this.values = values;
    }
  }

  private final Limits limits;
  private final int outputLimit;
  private Instant now;
  private int invocations;

  private Value refusal;
  private int nesting;

  /**
   * C's {@code mudstate.lock_nest_lev}: how many {@code @obj} lock indirections are being evaluated
   * right now, across every nested evaluation of this command.
   */
  private int lockNestLevel;

  /** Unset slots are {@code null}; {@link #getRegister} hides that as {@code ""}. */
  private final Value[] registers = new Value[REGISTER_COUNT];

  /**
   * Active {@code iter()} loop frames, innermost on top, pushed/popped around each loop. An empty
   * stack means "not currently in a loop," which is the runtime signal {@code LoopExpressions} (the
   * {@code ##}/{@code #@}/{@code #!} substitutions) use to fall back to literal text.
   */
  private final Deque<LoopFrame> loopStack = new ArrayDeque<>();

  /**
   * {@code switch()}/{@code switchall()} subjects, innermost on top: C's {@code
   * mudstate.switch_token} (read as {@code #$}) with {@code in_switch} as the depth.
   */
  private final Deque<Value> switchStack = new ArrayDeque<>();

  /** {@code eval.c}'s trace cache; created by the first traced scan, so a command pays nothing. */
  private TraceCache trace;

  private static final class TraceCache {
    /** No traced scan is running ({@code tcache_top}). */
    boolean top = true;

    /** Lines recorded since the outermost traced scan began, kept or not ({@code tcache_count}). */
    int count;

    /** The kept lines, {@code {text, result}}, newest first ({@code tcache_head}). */
    final Deque<String[]> lines = new ArrayDeque<>();
  }

  /**
   * C's {@code mudstate.curr_player}/{@code curr_enactor}: who runs this command and who caused it
   * -- what {@code notify_check}'s NOSPOOF tag compares against.
   */
  private DbRef currentPlayer = DbRef.NOTHING;

  private DbRef currentEnactor = DbRef.NOTHING;

  /** C's {@code mudstate.curr_cmd} ({@code %c}): the command line as typed, leading spaces cut. */
  private String currentCommand = "";

  /** C's {@code mudstate.ntfy_nest_lev}: {@code notify_check} calls in progress. */
  private int notifyNesting;

  /** The request this command runs for (its player's messages are captured), or null. */
  private RequestContext request;

  /** Where notifications go instead of being queued here (a server's connections); or null. */
  private Sink sink;

  /** Queued notifications per target, see {@link #notify}; created on the first one. */
  private Map<DbRef, OutputQueue> output;

  /** Numbers every notification, so {@link #notifications} can merge the targets' queues. */
  private long notificationCount;

  public CommandState() {
    this(Limits.DEFAULT, DEFAULT_OUTPUT_LIMIT);
  }

  public CommandState(Limits limits) {
    this(limits, DEFAULT_OUTPUT_LIMIT);
  }

  /**
   * @param outputLimit {@code output_limit}: the most bytes of notifications held per target
   */
  public CommandState(Limits limits, int outputLimit) {
    this.limits = limits;
    this.outputLimit = outputLimit;
  }

  /**
   * Marks {@code result} as a refused call's: a wrong argument, a permission or a limit, not an
   * answer. For a module that wants a failure told apart from text that merely looks like one.
   *
   * @return {@code result}
   */
  public Value refuse(Value result) {
    refusal = result;
    return result;
  }

  /** The result last {@linkplain #refuse marked}, compared by identity, or {@code null}. */
  public Value refusal() {
    return refusal;
  }

  public void clearRefusal() {
    refusal = null;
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
      return refuse(RECURSION_LIMIT_EXCEEDED);
    }
    if (invocations >= limits.invocations()) {
      return refuse(INVOCATION_LIMIT_EXCEEDED);
    }
    return null;
  }

  /**
   * Records a message for {@code target}, as C's {@code notify()} would send it -- e.g. {@code
   * match_thing}'s "I don't see that here." to the executor: to the {@link Sink} if there is one,
   * else held here for whoever runs the command (the oracle harness shows the viewer's before the
   * result, as {@code think} does).
   *
   * <p>Held here, like C's {@code queue_write}, each target's queue holds at most {@code
   * output_limit} bytes (a message counts with its CRLF): when a new message would pass that, the
   * oldest of that target's messages are dropped until it fits, and counted in {@link #outputLost}.
   * The newest message is always kept, as C always queues the text it's given.
   */
  public void notify(DbRef target, String message) {
    if (pipeOutput != null && target.equals(pipeObject)) {
      // raw_notify in a pipe: the piping object's output is captured, each line with its CRLF
      if (!message.isEmpty()) {
        Lbuf.appendSafeStr(pipeOutput, message);
        Lbuf.appendTruncating(pipeOutput, "\r\n");
      }
      return;
    }
    if (divertedTo(target)) {
      request.capture(message);
      return;
    }
    deliver(target, message);
  }

  /** Makes this command run for {@code request} (null: none). */
  public void setRequest(RequestContext request) {
    this.request = request;
  }

  /** The request this command runs for, if it's still open; else {@code null}. */
  public RequestContext request() {
    return request != null && request.isOpen() ? request : null;
  }

  /** Whether {@code target}'s messages go to this command's request instead of being delivered. */
  private boolean divertedTo(DbRef target) {
    return request != null && request.isOpen() && target.equals(request.player());
  }

  /**
   * {@code raw_broadcast}'s delivery to one connected player: as {@link #notify}, but never into a
   * pipe, as C writes to the connections directly.
   */
  public void broadcast(DbRef target, String message) {
    deliver(target, message);
  }

  private void deliver(DbRef target, String message) {
    if (sink != null) {
      sink.notify(target, message);
      return;
    }
    if (output == null) {
      output = new HashMap<>();
    }
    output
        .computeIfAbsent(target, t -> new OutputQueue())
        .add(new Queued(notificationCount++, new Notification(target, message)), outputLimit);
  }

  /**
   * Where a command's messages go as they're made, instead of {@link #notifications}: a server's
   * {@code raw_notify}, which queues them on the target's connections.
   */
  public interface Sink {
    /** {@code raw_notify}: the message and a line ending. */
    void notify(DbRef target, String message);

    /** {@code raw_notify_newline}: just a line ending. */
    void notifyNewline(DbRef target);

    /** {@code raw_notify_html}: the message as it is, no line ending. */
    void notifyHtml(DbRef target, String message);
  }

  /** Sends every later {@link #notify} to {@code sink} (null: queue them here again). */
  public void setSink(Sink sink) {
    this.sink = sink;
  }

  /**
   * {@code raw_notify_html}: an HTML message, which a connection gets without a line ending; kept
   * here like any other notification when there's no {@link Sink}.
   */
  public void notifyHtml(DbRef target, String message) {
    if (pipeOutput != null && target.equals(pipeObject)) {
      if (!message.isEmpty()) {
        Lbuf.appendSafeStr(pipeOutput, message);
      }
      return;
    }
    if (divertedTo(target)) {
      return; // a request's answer is plain text
    }
    if (sink != null) {
      sink.notifyHtml(target, message);
    } else {
      notify(target, message);
    }
  }

  /** {@code raw_notify_newline}: an empty line (which {@link #notify} wouldn't send). */
  public void notifyNewline(DbRef target) {
    if (pipesFor(target)) {
      Lbuf.appendTruncating(pipeOutput, "\r\n");
    } else if (divertedTo(target)) {
      request.capture("");
    } else if (sink != null) {
      sink.notifyNewline(target);
    } else {
      deliver(target, "");
    }
  }

  /** The object whose output a piped command captures ({@code mudstate.poutobj}). */
  private DbRef pipeObject;

  /** The captured output ({@code mudstate.poutnew}); {@code null} outside a piped command. */
  private StringBuilder pipeOutput;

  /** {@code %|}: the previous piped command's output ({@code mudstate.pout}). */
  private String pipeInput = "";

  /**
   * Makes this a piped command ({@code mudstate.inpipe}): what {@code object} is told is captured
   * instead of delivered, for {@link #pipeOutput}.
   */
  public void startPipe(DbRef object) {
    pipeObject = object;
    pipeOutput = new StringBuilder();
  }

  /** Whether this is a piped command, capturing {@code object}'s output. */
  public boolean pipesFor(DbRef object) {
    return pipeOutput != null && object.equals(pipeObject);
  }

  /** What a piped command captured; {@code ""} for one that isn't. */
  public String pipeOutput() {
    return pipeOutput == null ? "" : pipeOutput.toString();
  }

  /** {@code %|}. */
  public String pipeInput() {
    return pipeInput;
  }

  public void setPipeInput(String text) {
    pipeInput = text;
  }

  /** Sets {@link #currentPlayer} and {@link #currentEnactor}. */
  public void setOrigin(DbRef player, DbRef enactor) {
    this.currentPlayer = player;
    this.currentEnactor = enactor;
  }

  /** C's {@code mudstate.curr_player}. */
  public DbRef currentPlayer() {
    return currentPlayer;
  }

  /** C's {@code mudstate.curr_enactor}. */
  public DbRef currentEnactor() {
    return currentEnactor;
  }

  /** C's {@code mudstate.curr_cmd}, read by {@code %c}; {@code ""} outside a command. */
  public String currentCommand() {
    return currentCommand;
  }

  public void setCurrentCommand(String command) {
    this.currentCommand = command;
  }

  /**
   * Enters a {@code notify_check}: false (and nothing entered) if that would reach {@code limit}
   * ({@code notify_recursion_limit}), else true -- pair it with {@link #exitNotify}.
   */
  public boolean enterNotify(int limit) {
    if (notifyNesting + 1 >= limit) {
      return false;
    }
    notifyNesting++;
    return true;
  }

  public void exitNotify() {
    notifyNesting--;
  }

  /** Every notification still queued, in the order they were made. */
  public List<Notification> notifications() {
    if (output == null) {
      return List.of();
    }
    List<Queued> all = new ArrayList<>();
    for (OutputQueue queue : output.values()) {
      all.addAll(queue.items);
    }
    all.sort(Comparator.comparingLong(Queued::sequence));
    return all.stream().map(Queued::notification).toList();
  }

  /**
   * How many bytes of notifications to {@code target} were dropped for {@code output_limit} (C's
   * {@code output_lost}).
   */
  public long outputLost(DbRef target) {
    OutputQueue queue = output == null ? null : output.get(target);
    return queue == null ? 0 : queue.lost;
  }

  private record Queued(long sequence, Notification notification) {
    long bytes() {
      return notification.message().length() + 2L; // the CRLF notify() adds
    }
  }

  /** One target's queued notifications, oldest first. */
  private static final class OutputQueue {
    private final Deque<Queued> items = new ArrayDeque<>();
    private long bytes;
    private long lost;

    void add(Queued queued, int limit) {
      items.addLast(queued);
      bytes += queued.bytes();
      while (bytes > limit && items.size() > 1) {
        long dropped = items.removeFirst().bytes();
        bytes -= dropped;
        lost += dropped;
      }
    }
  }

  /**
   * The function invocations so far this command ({@code mudstate.func_invk_ctr}), the running one
   * included.
   */
  public int invocationCount() {
    return invocations;
  }

  /**
   * Sets the invocation count back to {@code count}: {@code search_perform} gives every object's
   * {@code eval} the count it started with.
   */
  public void restoreInvocations(int count) {
    invocations = count;
  }

  /**
   * How many function dispatches are running right now ({@code mudstate.func_nest_lev}), the
   * innermost included.
   */
  public int nestingLevel() {
    return nesting;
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

  /** Enters one more lock indirection; returns the new depth. */
  public int enterLock() {
    return ++lockNestLevel;
  }

  /** Leaves a lock indirection. */
  public void exitLock() {
    lockNestLevel--;
  }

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
   * Sets register {@code %q<index>}, cut to an LBUF ({@link Lbuf#MAX_LENGTH}) like C's register
   * buffers.
   *
   * @throws IndexOutOfBoundsException if {@code index} isn't {@link #isValidRegister valid}
   */
  public void setRegister(int index, Value value) {
    registers[checkRegister(index)] = Lbuf.cap(value);
  }

  /**
   * The {@code %q} registers as they are now, for {@link #restoreRegisters} -- what {@code
   * ulocal()}, {@code localize()} and lock evaluation put back afterwards.
   */
  public RegisterSnapshot saveRegisters() {
    return new RegisterSnapshot(registers.clone());
  }

  /** The {@code %q} registers' texts ({@code ""} for unset), as a queue entry keeps them. */
  public String[] registerTexts() {
    String[] texts = new String[REGISTER_COUNT];
    for (int i = 0; i < REGISTER_COUNT; i++) {
      texts[i] = registers[i] == null ? "" : registers[i].asString();
    }
    return texts;
  }

  /** Sets the {@code %q} registers from {@link #registerTexts} (missing ones unset). */
  public void loadRegisters(String[] texts) {
    for (int i = 0; i < REGISTER_COUNT; i++) {
      String text = texts != null && i < texts.length ? texts[i] : null;
      registers[i] = text == null || text.isEmpty() ? null : Value.of(text);
    }
  }

  /** Puts back registers from {@link #saveRegisters}. */
  public void restoreRegisters(RegisterSnapshot saved) {
    System.arraycopy(saved.values, 0, registers, 0, REGISTER_COUNT);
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

  /**
   * {@code tcache_empty}: a traced scan begins; true if it's the outermost one (which then resets
   * the count).
   */
  public boolean traceBegin() {
    if (trace == null) {
      trace = new TraceCache();
    }
    if (trace.top) {
      trace.top = false;
      trace.count = 0;
      return true;
    }
    return false;
  }

  /** {@code tcache_add}: a finished scan's line, if its result differs from its text. */
  public void traceAdd(String text, String result, int limit) {
    if (text.equals(result)) {
      return;
    }
    trace.count++;
    if (trace.count <= limit) {
      trace.lines.push(new String[] {text, result});
    }
  }

  /** Lines recorded since the outermost traced scan began, dropped ones included. */
  public int traceCount() {
    return trace.count;
  }

  /** {@code tcache_finish}: the kept lines, newest first, and the cache reset. */
  public List<String[]> traceFinish() {
    List<String[]> lines = List.copyOf(trace.lines);
    trace.lines.clear();
    trace.top = true;
    trace.count = 0;
    return lines;
  }
}
