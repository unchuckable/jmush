package com.github.unchuckable.jmush.model;

import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * C's {@code ITER_PARENTS}: an object, then its {@code @parent}, and so on up, through good objects
 * and at most {@code parent_recursion_limit} levels. The hottest walks ({@link
 * AttributeAccess#getInherited}, matching {@code $}-commands and exits) spell the loop out, to stay
 * free of the iterator.
 */
public final class Parents {

  private Parents() {
    // static helper, do not instantiate
  }

  /** {@code thing} and its parents, nearest first; nothing if {@code thing} isn't a good object. */
  public static Iterable<MushObject> chain(Database db, MushObject thing) {
    return () -> new Chain(db, thing);
  }

  /** Looks a parent up only when the walk goes on to it. */
  private static final class Chain implements Iterator<MushObject> {

    private final Database db;
    private final int limit;
    private MushObject current;
    private int level;
    private boolean ready = true;

    private Chain(Database db, MushObject thing) {
      this.db = db;
      this.limit = db.config().parentRecursionLimit();
      this.current = thing;
    }

    @Override
    public boolean hasNext() {
      if (!ready) {
        current = db.get(current.getParent());
        ready = true;
      }
      return level < limit && MushObject.isGood(current);
    }

    @Override
    public MushObject next() {
      if (!hasNext()) {
        throw new NoSuchElementException();
      }
      level++;
      ready = false;
      return current;
    }
  }
}
