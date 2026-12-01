package com.github.unchuckable.jmush.model;

/**
 * Where a permission check runs: the database, plus a way to evaluate locks. Control and
 * examination ({@link AttributeAccess#controls}, {@link AttributeAccess#examinable}) can depend on
 * a zone's ControlLock ({@code check_zone}), and a lock can run softcode ({@code attr/value} keys)
 * -- which needs the current command's state, so the evaluation layer supplies it: {@code
 * mushcode.ExecutionContext} is the perspective every function runs in.
 */
public interface Perspective {

  /** The database the check reads. */
  Database database();

  /**
   * {@code could_doit(player, thing, lock)}: does {@code player} pass {@code thing}'s lock {@code
   * lock}?
   */
  boolean couldDoit(MushObject player, MushObject thing, AttributeDefinition lock);

  /**
   * A perspective that can't evaluate locks -- for model code and tests that run no softcode. A
   * check that actually needs a lock (a zone with a ControlLock, say) throws rather than guess.
   */
  static Perspective withoutLocks(Database db) {
    return new Perspective() {
      @Override
      public Database database() {
        return db;
      }

      @Override
      public boolean couldDoit(MushObject player, MushObject thing, AttributeDefinition lock) {
        throw new UnsupportedOperationException(
            "lock evaluation needs an execution context: " + thing.getDbRef() + "/" + lock.name());
      }
    };
  }
}
