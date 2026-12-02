package com.github.unchuckable.jmush.config;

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
 */
public record ConfigDirective(
    String name,
    String handler,
    String field,
    String cDefault,
    String description,
    String readAccess) {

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

    public ConfigDirective build() {
      return new ConfigDirective(
          java.util.Objects.requireNonNull(name, "name"),
          handler,
          field,
          cDefault,
          description,
          readAccess);
    }
  }
}
