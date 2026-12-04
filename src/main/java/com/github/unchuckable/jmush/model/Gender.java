package com.github.unchuckable.jmush.model;

/** {@code get_gender}'s four genders, from an object's {@code Sex} attribute. */
public enum Gender {
  NEUTER,
  FEMALE,
  MALE,
  PLURAL;

  /**
   * {@code get_gender}: from the first letter of the (inherited) {@code Sex} -- {@code P} plural,
   * {@code M} male, {@code F}/{@code W} female, anything else (or nothing) neuter.
   */
  public static Gender of(Database db, MushObject of) {
    String sex = AttributeAccess.getInherited(db, of, BuiltinAttributes.SEX).text();
    if (sex.isEmpty()) {
      return NEUTER;
    }
    return switch (sex.charAt(0)) {
      case 'P', 'p' -> PLURAL;
      case 'M', 'm' -> MALE;
      case 'F', 'f', 'W', 'w' -> FEMALE;
      default -> NEUTER;
    };
  }
}
