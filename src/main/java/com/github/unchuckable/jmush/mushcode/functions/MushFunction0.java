package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;

/** A zero-argument {@code @MushFunction}-annotated method's natural shape (e.g. {@code pi()}). */
@FunctionalInterface
public interface MushFunction0 {
  Value apply(ExecutionContext context);
}
