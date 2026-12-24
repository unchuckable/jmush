package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.DbRef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * A listing function's result ({@code lcon()}, {@code lattr()}): the text mushcode sees, cut at the
 * LBUF as C cuts it, plus every element, uncut, for scripts. To mushcode it is its text, and equal
 * to any {@link Value} with the same.
 *
 * <p>The elements are only what the text would split into if nothing was cut and no element holds a
 * separator or is empty.
 */
public final class ListValue extends Value {

  private final List<String> items;

  private ListValue(String text, List<String> items) {
    super(text);
    this.items = Collections.unmodifiableList(items);
  }

  /** {@code items} with the text a function has joined by its own rule. */
  public static ListValue of(String text, List<String> items) {
    return new ListValue(text, items);
  }

  /**
   * {@code items} separated by spaces and cut wherever the buffer ends: C's {@code safe_dbref} and
   * {@code safe_chr} loops, for dbrefs and numbers.
   */
  public static ListValue ofNumbers(List<String> items) {
    StringBuilder out = new StringBuilder();
    for (String item : items) {
      if (out.length() >= Lbuf.MAX_LENGTH) {
        break;
      }
      if (out.length() > 0) {
        out.append(' ');
      }
      Lbuf.appendTruncating(out, item);
    }
    return new ListValue(out.toString(), items);
  }

  /** {@link #ofNumbers} for dbrefs. */
  public static ListValue ofDbRefs(Collection<DbRef> refs) {
    List<String> items = new ArrayList<>(refs.size());
    for (DbRef ref : refs) {
      items.add(Value.ofDbRef(ref).asString());
    }
    return ofNumbers(items);
  }

  /** {@code items} separated by spaces, each written with {@code safe_str}'s rule: for names. */
  public static ListValue ofNames(Collection<String> names) {
    List<String> items = new ArrayList<>(names);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < items.size(); i++) {
      if (i > 0) {
        Lbuf.appendTruncating(out, " ");
      }
      Lbuf.appendSafeStr(out, items.get(i));
    }
    return new ListValue(out.toString(), items);
  }

  /** Every element, whether or not the text had room for it. */
  public List<String> items() {
    return items;
  }
}
