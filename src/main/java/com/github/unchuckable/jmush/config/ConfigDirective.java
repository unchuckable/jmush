package com.github.unchuckable.jmush.config;

import java.util.Objects;

/**
 * One entry of TinyMUSH 3.0's {@code conftable} (see {@link ConfigDirectives}): what C knows about
 * a {@code netmush.conf} directive, whether or not jmush honors it yet.
 *
 * @param handler C's parse routine ({@code cf_bool}, {@code cf_int}, {@code cf_alias}, ...)
 * @param field the {@code mudconf} field it sets, or {@code ""}
 * @param cDefault the literal {@code cf_init} assigns, or {@code ""} if not a simple literal
 * @param description C's help text (boolean directives) or kind (alias directives), or {@code ""}
 * @param readAccess C's {@code rperms}, who may read it with {@code config()} ({@code CA_PUBLIC},
 *     {@code CA_WIZARD}, {@code CA_GOD}, ..., possibly {@code |}-combined)
 * @param extra the entry's {@code extra} argument: a number where C passes one (the buffer size
 *     {@code cf_string} truncates to, the cap {@code cf_int} checks), resolved from {@code
 *     alloc.h}'s buffer sizes; else as written (a name table, a flag), or {@code ""} where it is
 *     {@code description}
 */
public record ConfigDirective(
    String name,
    String handler,
    String field,
    String cDefault,
    String description,
    String readAccess,
    String extra) {

  /**
   * Who may read a directive with {@code config()}: C's {@code CA_*} permission bits, as far as
   * jmush grants them. Combinations and the bits that need more than a player's own rank ({@code
   * CA_DISABLED} and the like) are {@link #RESTRICTED}, which nobody passes.
   */
  public enum ReadAccess {
    PUBLIC,
    WIZARD,
    GOD,
    RESTRICTED;

    static ReadAccess of(String cPermissions) {
      return switch (cPermissions) {
        case "CA_PUBLIC" -> PUBLIC;
        case "CA_WIZARD" -> WIZARD;
        case "CA_GOD" -> GOD;
        default -> RESTRICTED;
      };
    }
  }

  /** {@link #readAccess} as a {@link ReadAccess}. */
  public ReadAccess readLevel() {
    return ReadAccess.of(readAccess);
  }

  /** {@link #extra} as a number, {@code 0} if it isn't one (C's "no limit" for {@code cf_int}). */
  public int numericExtra() {
    int value = 0;
    for (int i = 0; i < extra.length(); i++) {
      char c = extra.charAt(i);
      if (c < '0' || c > '9') {
        return 0;
      }
      value = value * 10 + (c - '0');
    }
    return value;
  }

  public static Builder builder() {
    return new Builder();
  }

  /** Every field defaults to {@code ""} except {@code name}, which is required. */
  public static final class Builder {
    private String name;
    private String handler = "";
    private String field = "";
    private String cDefault = "";
    private String description = "";
    private String readAccess = "";
    private String extra = "";

    private Builder() {}

    public Builder name(String name) {
      this.name = name;
      return this;
    }

    public Builder handler(String handler) {
      this.handler = handler;
      return this;
    }

    public Builder field(String field) {
      this.field = field;
      return this;
    }

    public Builder cDefault(String cDefault) {
      this.cDefault = cDefault;
      return this;
    }

    public Builder description(String description) {
      this.description = description;
      return this;
    }

    public Builder readAccess(String readAccess) {
      this.readAccess = readAccess;
      return this;
    }

    public Builder extra(String extra) {
      this.extra = extra;
      return this;
    }

    public ConfigDirective build() {
      return new ConfigDirective(
          Objects.requireNonNull(name, "name"),
          handler,
          field,
          cDefault,
          description,
          readAccess,
          extra);
    }
  }
}
