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
      "production patch FIX_ANSI (assumed mapping): ansi() restarts its colors after every reset"
          + " in its text, so nested ansi() calls don't end the outer colors"),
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
      "production patch SAVE_INVOKER: %@ is the object that last called u(), ulocal(), eval() or"
          + " get_eval() -- one game-wide value, never restored"),
  FUNCTION_OBJU(
      "production patch FUNCTION_OBJU: obju(), u() fetched as the caller and evaluated as another"
          + " object (objeval()'s rules), registers kept as ulocal()"),
  PROGRAM_FUNCTION("production patch PROGRAM_FUNCTION: program(), @program as a function");

  private static final Map<String, ProductionPatch> BY_DIRECTIVE = new HashMap<>();

  static {
    for (ProductionPatch patch : values()) {
      BY_DIRECTIVE.put(patch.directive, patch);
    }
  }

  private final String directive;
  private final String description;

  ProductionPatch(String description) {
    this.directive = CLocale.toLower(name());
    this.description = "jmush only, " + description;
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
