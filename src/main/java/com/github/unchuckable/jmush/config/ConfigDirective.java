package com.github.unchuckable.jmush.config;

import java.util.Objects;

/**
 * One entry of TinyMUSH 3.0's {@code conftable} (see {@link ConfigDirectives}): what C knows about
 * a {@code netmush.conf} directive, whether or not jmush honors it yet.
 *
 * @param handler C's parse routine, as far as jmush tells them apart
 * @param field the {@code mudconf} field it sets, or {@code ""}
 * @param cDefault the literal {@code cf_init} assigns, or {@code ""} if not a simple literal
 * @param description C's help text (boolean directives) or kind (alias directives), or {@code ""}
 * @param readAccess C's {@code rperms}, who may read it with {@code config()} ({@code CA_PUBLIC},
 *     {@code CA_WIZARD}, {@code CA_GOD}, ..., possibly {@code |}-combined)
 * @param limit the entry's {@code extra} argument where C passes a number there (the buffer size
 *     {@code cf_string} truncates to, the cap {@code cf_int} checks), resolved from {@code
 *     alloc.h}'s buffer sizes; {@code 0} -- C's "no limit" -- where it is anything else
 */
public record ConfigDirective(
    String name,
    Handler handler,
    String field,
    String cDefault,
    String description,
    String readAccess,
    int limit) {

  /** C's parse routine for a directive: the ones jmush reads values with, else {@link #OTHER}. */
  public enum Handler {
    /** {@code cf_bool}. */
    BOOL,
    /** {@code cf_int}. */
    INT,
    /** {@code cf_string}. */
    STRING,
    /** {@code cf_const}: a number that can't be changed. */
    CONST,
    /** Any other routine ({@code cf_alias}, {@code cf_access}, {@code cf_site}, ...). */
    OTHER;

    /** The kind of the C routine named {@code cName} ({@code cf_bool}, ...). */
    public static Handler of(String cName) {
      return switch (cName) {
        case "cf_bool" -> BOOL;
        case "cf_int" -> INT;
        case "cf_string" -> STRING;
        case "cf_const" -> CONST;
        default -> OTHER;
      };
    }

    /** Whether {@code config()} shows the value as a number ({@code cf_display}). */
    public boolean numeric() {
      return this == BOOL || this == INT || this == CONST;
    }
  }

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

  /** A catalog {@code extra} column as a {@link #limit}: its digits, {@code 0} if it isn't one. */
  static int limitOf(String extra) {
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

  /**
   * Every text field defaults to {@code ""}, {@code handler} to {@link Handler#OTHER}, {@code
   * limit} to {@code 0}, except {@code name}, which is required.
   */
  public static final class Builder {
    private String name;
    private Handler handler = Handler.OTHER;
    private String field = "";
    private String cDefault = "";
    private String description = "";
    private String readAccess = "";
    private int limit;

    private Builder() {}

    public Builder name(String name) {
      this.name = name;
      return this;
    }

    public Builder handler(Handler handler) {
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

    public Builder limit(int limit) {
      this.limit = limit;
      return this;
    }

    public ConfigDirective build() {
      return new ConfigDirective(
          Objects.requireNonNull(name, "name"),
          Objects.requireNonNull(handler, "handler"),
          field,
          cDefault,
          description,
          readAccess,
          limit);
    }
  }
}
