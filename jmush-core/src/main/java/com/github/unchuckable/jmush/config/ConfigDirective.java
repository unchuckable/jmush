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
 * @param setAccess C's {@code flags}, who may change it with {@code @admin} ({@code CA_GOD}, {@code
 *     CA_WIZARD} or {@code CA_STATIC}: never at runtime)
 */
public record ConfigDirective(
    String name,
    Handler handler,
    String field,
    String cDefault,
    String description,
    String readAccess,
    int limit,
    String setAccess) {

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

    /** The level of {@code CA_*} bits: one of the plain ranks, else restricted. */
    public static ReadAccess of(int bits) {
      return switch (bits) {
        case 0 -> PUBLIC;
        case CA_WIZARD -> WIZARD;
        case CA_GOD -> GOD;
        default -> RESTRICTED;
      };
    }
  }

  // command.h's CA_* bits, as far as conftable names them
  static final int CA_GOD = 0x00000001;
  static final int CA_WIZARD = 0x00000002;
  static final int CA_DISABLED = 0x02000000;
  static final int CA_STATIC = 0x04000000;

  /**
   * {@code CA_*} names, {@code |}-combined as {@code conftable} writes them, as their bits: {@code
   * CA_PUBLIC} (or nothing) is 0; an unknown name counts as {@code CA_DISABLED}.
   */
  static int accessBits(String cPermissions) {
    int bits = 0;
    for (String part : cPermissions.split("\\|")) {
      bits |=
          switch (part.trim()) {
            case "", "CA_PUBLIC" -> 0;
            case "CA_GOD" -> CA_GOD;
            case "CA_WIZARD" -> CA_WIZARD;
            case "CA_STATIC" -> CA_STATIC;
            default -> CA_DISABLED;
          };
    }
    return bits;
  }

  /** {@link #readAccess} as {@code CA_*} bits. */
  public int readBits() {
    return accessBits(readAccess);
  }

  /** {@link #setAccess} as {@code CA_*} bits. */
  public int setBits() {
    return accessBits(setAccess);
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
    private String setAccess = "";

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

    public Builder setAccess(String setAccess) {
      this.setAccess = setAccess;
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
          limit,
          setAccess);
    }
  }
}
