package com.github.unchuckable.jmush.config;

/**
 * One entry of TinyMUSH 3.0's {@code conftable} (see {@link ConfigDirectives}): what C knows about
 * a {@code netmush.conf} directive, whether or not jmush honors it yet.
 *
 * @param handler C's parse routine ({@code cf_bool}, {@code cf_int}, {@code cf_alias}, ...)
 * @param field the {@code mudconf} field it sets, or {@code ""}
 * @param cDefault the literal {@code cf_init} assigns, or {@code ""} if not a simple literal
 * @param description C's help text (boolean directives) or kind (alias directives), or {@code ""}
 */
public record ConfigDirective(
    String name, String handler, String field, String cDefault, String description) {}
