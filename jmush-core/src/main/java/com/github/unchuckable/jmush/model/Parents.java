package com.github.unchuckable.jmush.model;

import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * C's {@code ITER_PARENTS}: an object, then its {@code @parent}, and so on up, through good objects
 * and at most {@code parent_recursion_limit} levels. {@link #chain} is for ordinary walks; the
 * hottest ones ({@link AttributeAccess#getInherited}, matching {@code $}-commands and exits) are
 * plain loops around {@link #visits}, which allocate nothing.
 */
public final class Parents {

  private Parents() {
    // static helper, do not instantiate
  }

  /**
   * Whether a walk goes on to {@code x} (or {@code null}) as its {@code level}th object, from 0.
   */
  public static boolean visits(Database db, MushObject x, int level) {
    return MushObject.isGood(x) && level < db.config().parentRecursionLimit();
  }

  /** {@code thing} and its parents, nearest first; nothing if {@code thing} isn't a good object. */
  public static Iterable<MushObject> chain(Database db, MushObject thing) {
    return () -> new Chain(db, thing);
  }

  /** Looks a parent up only when the walk goes on to it. */
  private static final class Chain implements Iterator<MushObject> {

    private final Database db;
    private MushObject current;
    private int level;
    private boolean ready = true;

    private Chain(Database db, MushObject thing) {
      this.db = db;
      this.current = thing;
    }

    @Override
    public boolean hasNext() {
      if (!ready) {
        current = db.get(current.getParent());
        level++;
        ready = true;
      }
      return visits(db, current, level);
    }

    @Override
    public MushObject next() {
      if (!hasNext()) {
        throw new NoSuchElementException();
      }
      ready = false;
      return current;
    }
  }
}
