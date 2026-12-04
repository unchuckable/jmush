package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An object's softcode state that C keeps outside the database: its stack ({@code push()}/{@code
 * pop()}..., {@code mudstate.objstack_htab}) and its x-variables ({@code setx()}/{@code x()}/{@code
 * %_}, {@code mudstate.vars_htab}). It lives as long as the object does in this process: it
 * outlasts commands and connections, is never written to the database (so a restart loses it, as in
 * C), and is cleared per object only -- by {@code empty()}/{@code clearvars()}, and when the object
 * is really destroyed ({@code destroy_obj}). See {@link MushObject#getTransientState()}.
 *
 * <p>The limit counters are C's {@code db[].stack_count}/{@code vars_count}, updated exactly as C
 * updates them, drift included: a push onto a non-empty stack doesn't count, popping the last item
 * subtracts twice, and clearing variables subtracts for names that weren't set. So {@code
 * stack_limit} only bites on a stack's first item (count {@code <= 1} always), and the variable
 * count can go negative and then allow more than {@code variables_limit}. Kept because it's what
 * softcode sees.
 *
 * <p>A deliberate divergence on top of that (listed in DESIGN.md): the real number of stack items
 * and of variables is capped too, at the configured limit or {@link #HARD_LIMIT_FLOOR}, whichever
 * is larger -- a push or a new variable past it is refused like one the counter refuses. C has no
 * such cap, so the drift lets softcode grow an object's stack or variables without bound, and the
 * state outlives the command. The floor keeps everything the drift allows in ordinary use (C's
 * default limit is 50; {@code iter(lnum(2000),push(##))} leaves 1822 items there, 1000 here).
 *
 * <p>Variable names are stored as C's hash keys without the {@code <dbref>.} prefix: lowercased
 * (C-locale) and cut so the whole key fits C's 63-character sbuf -- see {@link #variableKey}. The
 * order {@link #variableNames()} lists them in is unspecified, as C's hash order is.
 */
public final class TransientState {

  // C's SBUF_SIZE minus the NUL: the longest "<dbref>.<name>" key safe_sb_str builds (mushcode's
  // Lbuf.SBUF_SIZE - 1; model doesn't depend on mushcode).
  private static final int KEY_LIMIT = 63;

  /**
   * The least hard cap on stack items and on variables, whatever the configured limit (see the
   * class javadoc).
   */
  public static final int HARD_LIMIT_FLOOR = 1000;

  // the stack, bottom first: the top (C's list head) is the last element
  private final List<String> stack = new ArrayList<>();
  private int stackCount;

  private final Map<String, String> variables = new HashMap<>();
  private int variablesCount;

  private ObjectStructures structures;

  /** The real-size cap for a configured {@code limit}: at least {@link #HARD_LIMIT_FLOOR}. */
  public static int hardLimit(int limit) {
    return Math.max(limit, HARD_LIMIT_FLOOR);
  }

  // --- stack ---

  /** How many items are on the stack. */
  public int stackSize() {
    return stack.size();
  }

  /** The item {@code pos} places below the top (0 is the top), or {@code null} if none. */
  public String stackItem(int pos) {
    return pos >= 0 && pos < stack.size() ? stack.get(stack.size() - 1 - pos) : null;
  }

  /**
   * Pushes {@code data} on top ({@code stack_set} with a new head): ignored if the count is already
   * at {@code limit}, or the stack really holds {@link #hardLimit} items; only a push onto an empty
   * stack counts.
   *
   * <p>C makes the same limit check when {@code pop()}/{@code swap()} replace a non-empty stack's
   * head, and frees live data when it fails; with the count never above 1, that needs a {@code
   * stack_limit} of 1 or less and is unreachable even then, so it isn't modeled.
   */
  public void push(String data, int limit) {
    if (stackCount + 1 > limit || stack.size() >= hardLimit(limit)) {
      return;
    }
    if (stack.isEmpty()) {
      stackCount++;
    }
    stack.add(data);
  }

  /**
   * Removes up to {@code count} items starting {@code pos} below the top, top first, and returns
   * them; nothing if there's no item at {@code pos}. Each removed item subtracts one from the count
   * and, when the removal started at the top and empties the stack, C's {@code stack_set(NULL)}
   * subtracts another.
   */
  public List<String> remove(int pos, int count) {
    if (pos < 0 || pos >= stack.size()) {
      return List.of();
    }
    List<String> removed = new ArrayList<>();
    int index = stack.size() - 1 - pos;
    for (int i = 0; i < count && index >= 0; i++, index--) {
      removed.add(stack.remove(index));
      stackCount--;
    }
    if (pos == 0 && stack.isEmpty()) {
      stackCount--;
    }
    return removed;
  }

  /** Swaps the top two items; {@code false} (and nothing changes) if there are fewer than two. */
  public boolean swap() {
    int n = stack.size();
    if (n < 2) {
      return false;
    }
    String top = stack.get(n - 1);
    stack.set(n - 1, stack.get(n - 2));
    stack.set(n - 2, top);
    return true;
  }

  /** {@code stack_clr}: empties the stack and resets the count -- only if there is a stack. */
  public void clearStack() {
    if (!stack.isEmpty()) {
      stack.clear();
      stackCount = 0;
    }
  }

  // --- variables ---

  /**
   * C's variable key for {@code name} on {@code object}, without the {@code <dbref>.} prefix:
   * lowercased, and cut so that the prefixed key has at most 63 characters (so the longest name
   * depends on the dbref's length). Returns {@code name} itself when it's already that.
   */
  public static String variableKey(MushObject object, String name) {
    int max = KEY_LIMIT - prefixLength(object.getDbRef().number());
    String key = name.length() > max ? name.substring(0, Math.max(max, 0)) : name;
    return CLocale.toLower(key);
  }

  private static int prefixLength(int number) {
    int digits = number < 0 ? 2 : 1;
    for (int n = Math.abs(number); n >= 10; n /= 10) {
      digits++;
    }
    return digits + 1;
  }

  /** The variable stored under {@code key} (exactly, see {@link #variableKey}), or {@code null}. */
  public String variable(String key) {
    return variables.get(key);
  }

  /**
   * {@code set_xvar}: sets the variable {@code key} to {@code data}, or deletes it if {@code data}
   * is empty. A new variable is refused once the count is at {@code limit}, or there really are
   * {@link #hardLimit} variables.
   */
  public void setVariable(String key, String data, int limit) {
    if (variables.containsKey(key)) {
      if (data.isEmpty()) {
        variables.remove(key);
        variablesCount--;
      } else {
        variables.put(key, data);
      }
    } else if (variablesCount + 1 <= limit
        && variables.size() < hardLimit(limit)
        && !data.isEmpty()) {
      variables.put(key, data);
      variablesCount++;
    }
  }

  /**
   * {@code clear_xvars}: deletes each of {@code keys}, then subtracts their number from the count
   * whether they were set or not.
   */
  public void clearVariables(Collection<String> keys) {
    for (String key : keys) {
      variables.remove(key);
    }
    variablesCount -= keys.size();
  }

  /** {@code xvars_clr}: deletes every variable and resets the count. */
  public void clearAllVariables() {
    variables.clear();
    variablesCount = 0;
  }

  // --- structures ---

  /** This object's structures and instances, created on first use. */
  public ObjectStructures structures() {
    if (structures == null) {
      structures = new ObjectStructures();
    }
    return structures;
  }

  /** {@link #structures()} if there are any yet, else {@code null}. */
  public ObjectStructures findStructures() {
    return structures;
  }

  /** The variables' names (keys), in no particular order; an unmodifiable view. */
  public Collection<String> variableNames() {
    return Collections.unmodifiableSet(variables.keySet());
  }
}
