package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.module.ScriptLanguage;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.squiddev.cobalt.Lua;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.Prototype;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LuaC;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.debug.DebugState;
import org.squiddev.cobalt.interrupt.InterruptAction;

/**
 * One game's Lua: the compile cache and the budget of the queue slot running now. Each call gets a
 * {@link LuaState} of its own, so nothing is shared between calls.
 */
final class LuaEngine implements ScriptLanguage {

  /** Per queue slot: instructions, milliseconds, and bytes allocated while Lua runs. */
  record Limits(int instructions, int millis, int bytes) {}

  /** The most {@code lua()} calls inside one another. */
  private static final int MAX_DEPTH = 10;

  /** The most characters of a string a script builds. */
  static final int MAX_STRING = 1 << 17;

  private static final int CACHED = 256;

  private static final com.sun.management.ThreadMXBean THREADS =
      (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

  /**
   * A limit reached. An {@code Error}, so no {@code pcall} or coroutine in the script catches it.
   */
  static final class LimitExceeded extends Error {
    LimitExceeded(String limit) {
      super(limit, null, false, false);
    }
  }

  /**
   * An unexpected failure in the server under a script, carried past the script's {@code pcall}s
   * (which catch any exception): the server rolls back for it, as for any other.
   */
  static final class HostFailure extends Error {
    HostFailure(Throwable cause) {
      super(null, cause, false, false);
    }
  }

  /** A script that failed, with what to say about it. */
  static final class Failed extends Exception {
    Failed(String message) {
      super(message, null, false, false);
    }
  }

  /** What runs under the budget. */
  interface Body<T> {
    T run(LuaState state) throws LuaError, CompileException, Failed;
  }

  private record Chunk(String name, String source) {}

  private final Database database;
  private final Limits limits;
  private final List<Integer> libraries;

  private final Map<Chunk, Prototype> compiled =
      new LinkedHashMap<Chunk, Prototype>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Chunk, Prototype> eldest) {
          return size() > CACHED;
        }
      };

  // the running slot's budget
  private long slot = -1;
  private long instructions;
  private long nanos;
  private long bytes;
  private String exceeded;

  // the outermost call running
  private int depth;
  private long startNanos;
  private long startBytes;

  LuaEngine(Database database, Limits limits, List<Integer> libraries) {
    this.database = database;
    this.limits = limits;
    this.libraries = libraries;
  }

  static LuaEngine of(ExecutionContext ctx) {
    return ctx.database().extension(LuaEngine.class);
  }

  /** The {@code lua_library} objects' numbers. */
  List<Integer> libraries() {
    return libraries;
  }

  @Override
  public String name() {
    return "lua";
  }

  @Override
  public Optional<String> check(String source) {
    try {
      compile(new LuaState(), "script", source);
      return Optional.empty();
    } catch (CompileException | LuaError e) {
      return Optional.of(firstLine(e.getMessage()));
    } catch (StackOverflowError e) {
      return Optional.of("too deeply nested");
    }
  }

  /** The compiled form of {@code source}, errors naming it {@code name}. */
  Prototype compile(LuaState state, String name, String source) throws CompileException, LuaError {
    Chunk chunk = new Chunk(name, source);
    Prototype prototype = compiled.get(chunk);
    if (prototype == null) {
      byte[] text = source.getBytes(StandardCharsets.ISO_8859_1);
      prototype = LuaC.compile(state, new ByteArrayInputStream(text), "=" + name);
      compiled.put(chunk, prototype);
    }
    return prototype;
  }

  /**
   * Runs {@code body} in a new state, counted against the queue slot's budget. A limit reached ends
   * the outermost call, and every later one of the slot.
   */
  <T> T run(Body<T> body) throws Failed {
    if (depth == 0 && slot != database.queue().slot()) {
      slot = database.queue().slot();
      instructions = 0;
      nanos = 0;
      bytes = 0;
      exceeded = null;
    }
    if (exceeded != null) {
      throw new Failed(exceeded);
    }
    if (depth >= MAX_DEPTH) {
      throw new Failed("too many nested calls");
    }
    boolean outermost = depth == 0;
    if (outermost) {
      startNanos = System.nanoTime();
      startBytes = THREADS.getCurrentThreadAllocatedBytes();
    }
    depth++;
    try {
      return body.run(newState());
    } catch (LimitExceeded e) {
      exceeded = e.getMessage();
      if (!outermost) {
        throw e;
      }
      throw new Failed(exceeded);
    } catch (HostFailure e) {
      if (!outermost) {
        throw e;
      }
      if (e.getCause() instanceof RuntimeException unexpected) {
        throw unexpected;
      }
      throw (Error) e.getCause();
    } catch (LuaError | CompileException e) {
      throw new Failed(firstLine(e.getMessage()));
    } catch (StackOverflowError e) {
      throw new Failed("stack overflow");
    } catch (OutOfMemoryError e) {
      throw new Failed("memory limit exceeded");
    } finally {
      depth--;
      if (outermost) {
        nanos += System.nanoTime() - startNanos;
        bytes += THREADS.getCurrentThreadAllocatedBytes() - startBytes;
      }
    }
  }

  /**
   * A state whose interrupt handler counts: it asks to be called again at once, so it runs before
   * every instruction and every step of a pattern match.
   */
  private LuaState newState() {
    LuaState[] self = new LuaState[1];
    self[0] =
        LuaState.builder()
            .interruptHandler(
                () -> {
                  checkConcat(self[0]);
                  count();
                  self[0].interrupt();
                  return InterruptAction.CONTINUE;
                })
            .build();
    self[0].interrupt();
    return self[0];
  }

  /**
   * Fails a concatenation just made if its result is too long. Cobalt joins strings lazily, as a
   * rope: doubling one costs next to no memory until its length overflows an int, so the memory
   * limit doesn't see it.
   */
  private static void checkConcat(LuaState state) {
    DebugFrame frame = DebugState.get(state).getStackUnsafe();
    if (frame == null || frame.closure == null || frame.pc <= 0) {
      return;
    }
    int last = frame.closure.getPrototype().code[frame.pc - 1];
    if (Lua.GET_OPCODE(last) == Lua.OP_CONCAT
        && frame.stack[Lua.GETARG_A(last)] instanceof LuaString string
        && string.length() > MAX_STRING) {
      throw new LimitExceeded("string length limit exceeded");
    }
  }

  /** A step of a library's own loop, against the budget. */
  void step() {
    count();
  }

  /**
   * The time and memory limits, now: after a step of the server's own work, which may have cost far
   * more than the instructions counted show.
   */
  void checkLimits() {
    if (bytes + THREADS.getCurrentThreadAllocatedBytes() - startBytes > limits.bytes()) {
      throw new LimitExceeded("memory limit exceeded");
    }
    if (nanos + System.nanoTime() - startNanos > limits.millis() * 1_000_000L) {
      throw new LimitExceeded("time limit exceeded");
    }
  }

  private void count() {
    if (++instructions > limits.instructions()) {
      throw new LimitExceeded("instruction limit exceeded");
    }
    // not every instruction, as reading the counter costs more than running one; no instruction
    // allocates more than a few hundred KiB (strings are bounded), so the overshoot is a few MiB
    if ((instructions & 31) == 0
        && bytes + THREADS.getCurrentThreadAllocatedBytes() - startBytes > limits.bytes()) {
      throw new LimitExceeded("memory limit exceeded");
    }
    if ((instructions & 255) == 0
        && nanos + System.nanoTime() - startNanos > limits.millis() * 1_000_000L) {
      throw new LimitExceeded("time limit exceeded");
    }
  }

  private static String firstLine(String message) {
    if (message == null) {
      return "error";
    }
    int end = message.indexOf('\n');
    return end < 0 ? message : message.substring(0, end);
  }
}
