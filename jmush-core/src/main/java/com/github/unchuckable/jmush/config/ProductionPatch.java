package com.github.unchuckable.jmush.config;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.HashMap;
import java.util.Map;

/**
 * The production build's local patches jmush models: one per {@code -D} flag of production's build
 * (its {@code version()} lists 34; see DESIGN.md's production patches), each switched by a
 * jmush-only boolean directive named after the flag in lowercase, default off -- off is vanilla
 * TinyMUSH 3.0, which the compatibility oracle runs. The patched source isn't available, so each is
 * modeled from its description in {@code denver-functions.txt}; {@link #description} says what was
 * modeled and flags guesses.
 *
 * <p>A patch that adds or replaces functions marks them with {@code @MushFunction(patch = ...)};
 * {@code FunctionRegistry.forConfig} includes them only when the switch is on. Others read their
 * switch with {@link MushConfig#patchEnabled} where they act.
 */
public enum ProductionPatch {
  FIX_ANSI(
      "production patch FIX_ANSI: ansi() goes back to its own colors where an ansi() inside it ends"
          + " (it ends with a code of its own, ESC[9m, which is sent as a reset)"),
  BOOLFIX(
      "production patch BOOLFIX: andbool() and orbool() evaluate their arguments one at a time"
          + " and stop at the first that decides the result"),
  ANYOF("production patch ANYOF: anyof(), or() that returns 0 if any argument is negative"),
  STRSPN("production patch STRSPN: strspn() and strnspn()"),
  POSALL("production patch POSALL: posall(), every position of a substring"),
  MATCHDELIM("production patch MATCHDELIM: matchdelim(), the outermost delimiter pair"),
  ITERSQ("production patch ITERSQ: itersq(), iter() without an output separator"),
  INVOKCTR("production patch INVOKCTR: invokctr() and recurctr(), the function counters"),
  LATTRLIMIT("production patch LATTRLIMIT: lattrlimit(), a slice of lattr()"),
  CRYPT_FUNCTION("production patch CRYPT_FUNCTION: crypt(), Unix crypt(3)"),
  ELOCKSTR("production patch ELOCKSTR: elockstr(), elock() with the lock key given as text"),
  ANSI_SUBST_FIX(
      "production patch ANSI_SUBST_FIX: %c and %C are color codes like %x and %X (TinyMUX's"
          + " spelling) instead of the current command"),
  SAVE_INVOKER(
      "production patch SAVE_INVOKER: %@ is the object that last called u(), ulocal(), eval(),"
          + " get_eval() or an @function -- one game-wide value, never restored"),
  FUNCTION_OBJU(
      "production patch FUNCTION_OBJU: obju(), u() fetched as the caller and evaluated as another"
          + " object (objeval()'s rules), registers kept as ulocal()"),
  PROGRAM_FUNCTION("production patch PROGRAM_FUNCTION: program(), @program as a function"),
  ATTRIB_WILDCARDS(
      "production patch ATTRIB_WILDCARDS: @attribute/access on a wildcard pattern (not saved) gives"
          + " new attributes matching it those flags, and /setaccess applies them to existing ones"),
  DECOMPILE_DB(
      "production patch DECOMPILE_DB: @decompile/db names the object by dbref and leaves out the"
          + " command creating it"),
  PEMIT_FIX(
      "production patch PEMIT_FIX: with pemit_any_object, @pemit/list (and pemit()) reaches"
          + " objects anywhere, as a single @pemit does"),
  MOVEHOOK(
      "production patch MOVEHOOK: every move of a thing or player evaluates MOVEBEFOREHOOK on the"
          + " movehook_before object and MOVEAFTERHOOK on the movehook_after object"),
  /**
   * No switch of its own: production's {@code comsys_bug} directive (the hook object, -1 for none)
   * already has the switch's name, so the patch is on when it names an object.
   */
  COMSYS_BUG(
      "production patch COMSYS_BUG: every channel message evaluates COMSYSHOOK on the comsys_bug"
          + " object (comsys module)",
      false),
  /** No switch of its own either: on when production's {@code newbie_channel} names a channel. */
  NEWBIE_CHANNEL(
      "production patch NEWBIE_CHANNEL: new players join the newbie_channel channel besides the"
          + " public one (comsys module)",
      false),
  MAIL_SEPARATOR(
      "production patch MAIL_SEPARATOR: @mail/forward puts a separator line after the forwarded"
          + " text"),
  TELEXIT("production patch TELEXIT: telexit(), moving an exit to another room");

  private static final Map<String, ProductionPatch> BY_DIRECTIVE = new HashMap<>();

  static {
    for (ProductionPatch patch : values()) {
      if (patch.switched) {
        BY_DIRECTIVE.put(patch.directive, patch);
      }
    }
  }

  private final String directive;
  private final String description;
  private final boolean switched;

  ProductionPatch(String description) {
    this(description, true);
  }

  ProductionPatch(String description, boolean switched) {
    this.directive = CLocale.toLower(name());
    this.description = "jmush only, " + description;
    this.switched = switched;
  }

  /**
   * Whether it has a boolean switch ({@link #directive}); one that hasn't is on when a directive of
   * its own says so ({@link MushConfig#patchEnabled}).
   */
  public boolean switched() {
    return switched;
  }

  /** The config directive switching it: the flag's name in lowercase, e.g. {@code fix_ansi}. */
  public String directive() {
    return directive;
  }

  /** What the switch does, for {@code describe()} and {@code config()}. */
  public String description() {
    return description;
  }

  /** The patch switched by {@code directive} (lowercase), or {@code null}. */
  public static ProductionPatch byDirective(String directive) {
    return BY_DIRECTIVE.get(directive);
  }
}
