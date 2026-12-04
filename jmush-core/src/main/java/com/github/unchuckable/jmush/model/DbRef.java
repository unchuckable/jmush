package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;

/** An object reference number ({@code dbref} in the C reference, a plain {@code int}). */
public record DbRef(int number) {

  /** {@code NOTHING} in db.h -- the null dbref. */
  public static final DbRef NOTHING = new DbRef(-1);

  /** {@code AMBIGUOUS}: a match with several candidates. */
  public static final DbRef AMBIGUOUS = new DbRef(-2);

  /** {@code HOME}: the virtual destination "the mover's home". */
  public static final DbRef HOME = new DbRef(-3);

  public static DbRef of(int number) {
    return new DbRef(number);
  }

  /**
   * Parses the canonical {@code #<int>} form (e.g. {@code "#123"}, {@code "#-1"}): {@code #}, an
   * optional {@code -} and ASCII digits, nothing else. The number is read by C's {@link
   * CNumbers#atoi}, so a huge one wraps to 32 bits. For tools and the oracle harness, which read
   * dbrefs back from server output; softcode reads dbrefs through {@link CNumbers#parseDbref}.
   *
   * @throws IllegalArgumentException if {@code text} isn't in that form
   */
  public static DbRef parse(String text) {
    int digits = text.length() > 1 && text.charAt(1) == '-' ? 2 : 1;
    if (text.length() <= digits || text.charAt(0) != '#') {
      throw new IllegalArgumentException("Not a valid dbref: " + text);
    }
    for (int i = digits; i < text.length(); i++) {
      if (!CLocale.isDigit(text.charAt(i))) {
        throw new IllegalArgumentException("Not a valid dbref: " + text);
      }
    }
    return new DbRef(CNumbers.atoi(text, 1, text.length()));
  }

  @Override
  public String toString() {
    return "#" + number;
  }

  /**
   * Appends the {@code #<number>} form to {@code out} directly, without the temporary string {@link
   * #toString()} makes -- for building dbref lists.
   */
  public StringBuilder appendTo(StringBuilder out) {
    return out.append('#').append(number);
  }
}
