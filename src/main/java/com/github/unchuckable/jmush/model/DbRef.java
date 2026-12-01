package com.github.unchuckable.jmush.model;

/** An object reference number ({@code dbref} in the C reference, a plain {@code int}). */
public final class DbRef {

  /** {@code NOTHING} in db.h -- the null dbref. */
  public static final DbRef NOTHING = new DbRef(-1);

  /** {@code AMBIGUOUS}: a match with several candidates. */
  public static final DbRef AMBIGUOUS = new DbRef(-2);

  /** {@code HOME}: the virtual destination "the mover's home". */
  public static final DbRef HOME = new DbRef(-3);

  private final int number;

  private DbRef(int number) {
    this.number = number;
  }

  public static DbRef of(int number) {
    return new DbRef(number);
  }

  /**
   * Parses the canonical {@code #<int>} form (e.g. {@code "#123"}, {@code "#-1"}) -- no surrounding
   * whitespace allowed; callers that want lenience trim first. The single dbref parser shared by
   * {@code Value.asDbRef} and anything model-side.
   *
   * @throws IllegalArgumentException if {@code text} isn't {@code #} followed by an {@code int}
   */
  public static DbRef parse(String text) {
    if (text.length() < 2 || text.charAt(0) != '#') {
      throw new IllegalArgumentException("Not a valid dbref: " + text);
    }
    try {
      return new DbRef(Integer.parseInt(text.substring(1)));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Not a valid dbref: " + text, e);
    }
  }

  public int getNumber() {
    return number;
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

  @Override
  public boolean equals(Object other) {
    return (other instanceof DbRef) && ((DbRef) other).number == number;
  }

  @Override
  public int hashCode() {
    return number;
  }
}
