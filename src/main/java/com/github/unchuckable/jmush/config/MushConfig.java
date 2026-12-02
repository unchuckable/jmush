package com.github.unchuckable.jmush.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The server configuration jmush honors, from {@code netmush.conf} (see {@link ConfigLoader}) or
 * C's defaults ({@link #defaults()}). Typed getters for the directives implemented so far; every
 * other directive is still read and classified (see {@link #diagnostics()}) so nothing in a real
 * config file is silently lost.
 *
 * <p>For debugging, each set value remembers where it came from ({@link #sourceOf}), and {@link
 * #describe()} renders the honored settings with their defaults, sources and C's descriptions. The
 * alias tables ({@code flag_alias}, {@code attr_alias}, {@code function_alias}) are kept as written
 * and resolved by their consumers, which also report targets that don't exist.
 */
public final class MushConfig {

  /** Where a value came from. */
  public record Source(String file, int line) {
    @Override
    public String toString() {
      return file + ":" + line;
    }
  }

  /** Something worth knowing about the configuration, without changing behavior. */
  public record Diagnostic(Kind kind, String directive, String detail, Source source) {
    public enum Kind {
      /** Not a TinyMUSH 3.0 directive at all -- C would log "Config directive not found". */
      UNKNOWN_DIRECTIVE,
      /**
       * A real C directive jmush doesn't implement yet; its value is recorded but has no effect.
       */
      NOT_HONORED,
      /** A value C would reject or read differently (C's behavior is kept). */
      INVALID_VALUE,
      /** An {@code include}d file couldn't be read. */
      INCLUDE_FAILED,
      /** An alias whose target doesn't exist (in C, or not yet in jmush), or that's shadowed. */
      ALIAS_PROBLEM
    }

    @Override
    public String toString() {
      return kind + " " + directive + (detail.isEmpty() ? "" : ": " + detail) + " (" + source + ")";
    }

    public static Builder builder() {
      return new Builder();
    }

    /** {@code detail} defaults to {@code ""}, {@code source} to {@code null} (unknown). */
    public static final class Builder {
      private Kind kind;
      private String directive;
      private String detail = "";
      private Source source;

      private Builder() {}

      public Builder kind(Kind kind) {
        this.kind = kind;
        return this;
      }

      public Builder directive(String directive) {
        this.directive = directive;
        return this;
      }

      public Builder detail(String detail) {
        this.detail = detail;
        return this;
      }

      public Builder source(Source source) {
        this.source = source;
        return this;
      }

      public Diagnostic build() {
        return new Diagnostic(
            java.util.Objects.requireNonNull(kind, "kind"),
            java.util.Objects.requireNonNull(directive, "directive"),
            detail,
            source);
      }
    }
  }

  /** The directives jmush honors, with how to describe their effect where C has no text. */
  static final List<String> HONORED =
      List.of(
          "read_remote_name",
          "read_remote_desc",
          "public_flags",
          "lattr_default_oldstyle",
          "function_invocation_limit",
          "function_recursion_limit",
          "parent_recursion_limit",
          "notify_recursion_limit",
          "lock_recursion_limit",
          "mud_name",
          "dark_sleepers",
          "see_owned_dark",
          "have_zones",
          "zone_recursion_limit",
          "stack_limit",
          "variables_limit",
          "structure_limit",
          "instance_limit",
          "no_ambiguous_match",
          "text_mode",
          "flag_alias",
          "attr_alias",
          "function_alias",
          "include");

  private boolean readRemoteName = false;
  private boolean readRemoteDesc = false;
  private boolean publicFlags = true;
  private boolean lattrOldstyle = false;
  private int functionInvocationLimit = 2500;
  private int functionRecursionLimit = 50;
  private int parentRecursionLimit = 10;
  private int notifyRecursionLimit = 20;
  private boolean noAmbiguousMatch = false;
  private int lockRecursionLimit = 20;
  private int stackLimit = 50;
  private int variablesLimit = 50;
  private int structureLimit = 100;
  private int instanceLimit = 100;
  private String mudName = "TinyMUSH";
  private boolean darkSleepers = true;
  private boolean seeOwnedDark = true;
  private boolean haveZones = true;
  private int zoneRecursionLimit = 20;
  private TextMode textMode = TextMode.COMPATIBLE;

  /**
   * Directives jmush adds beyond TinyMUSH's (C would report them as unknown), with their
   * descriptions -- {@link ConfigDirectives}' catalog only holds C's.
   */
  static final Map<String, String> JMUSH_DIRECTIVES =
      Map.of(
          "text_mode",
          "jmush only: compatible (ISO-8859-1, C-locale character rules, as TinyMUSH) or unicode"
              + " (planned)");

  private final Map<String, String> flagAliases = new LinkedHashMap<>();
  private final Map<String, String> attributeAliases = new LinkedHashMap<>();
  private final Map<String, String> functionAliases = new LinkedHashMap<>();
  private final Map<String, Source> sources = new LinkedHashMap<>();
  private final Map<String, String> unhonoredValues = new LinkedHashMap<>();
  private final List<Diagnostic> diagnostics = new ArrayList<>();

  MushConfig() {}

  /** TinyMUSH's built-in defaults ({@code cf_init}), as with no config file at all. */
  public static MushConfig defaults() {
    return new MushConfig();
  }

  /** {@code read_remote_name}: names are public, even to players not nearby. Default off. */
  public boolean readRemoteName() {
    return readRemoteName;
  }

  /** {@code read_remote_desc}: {@code Desc} is public, even to players not nearby. Default off. */
  public boolean readRemoteDesc() {
    return readRemoteDesc;
  }

  /** {@code public_flags}: flag information is public. Default on. */
  public boolean publicFlags() {
    return publicFlags;
  }

  /**
   * {@code lattr_default_oldstyle}: an unmatched {@code lattr()} is {@code ""}, not {@code #-1 NO
   * MATCH}.
   */
  public boolean lattrOldstyle() {
    return lattrOldstyle;
  }

  /** {@code function_invocation_limit}: function calls per command. Default 2500. */
  public int functionInvocationLimit() {
    return functionInvocationLimit;
  }

  /** {@code function_recursion_limit}: function-body nesting depth. Default 50. */
  public int functionRecursionLimit() {
    return functionRecursionLimit;
  }

  /**
   * {@code stack_limit} ({@code mudconf.stack_lim}): the most items an object stack may hold --
   * checked against C's drifting per-object count, see {@code TransientState}. Default 50.
   */
  public int stackLimit() {
    return stackLimit;
  }

  /**
   * {@code variables_limit} ({@code mudconf.numvars_lim}): the most x-variables an object may have.
   * Default 50.
   */
  public int variablesLimit() {
    return variablesLimit;
  }

  /**
   * {@code structure_limit} ({@code mudconf.struct_lim}): structures an object may define -- C
   * refuses only once the count <em>exceeds</em> it, so one more fits. Default 100.
   */
  public int structureLimit() {
    return structureLimit;
  }

  /**
   * {@code instance_limit} ({@code mudconf.instance_lim}): structure instances an object may have,
   * also one more than it says. Default 100.
   */
  public int instanceLimit() {
    return instanceLimit;
  }

  /** {@code parent_recursion_limit}: {@code @parent} levels walked. Default 10. */
  public int parentRecursionLimit() {
    return parentRecursionLimit;
  }

  /**
   * {@code notify_recursion_limit} (C's {@code ntfy_nest_lim}): besides notification nesting, how
   * many locations {@code room()}/{@code rloc()}/{@code where_room} follow outward. Default 20.
   */
  public int notifyRecursionLimit() {
    return notifyRecursionLimit;
  }

  /** {@code have_zones}: zones (and control through them) exist at all. Default on. */
  public boolean haveZones() {
    return haveZones;
  }

  /** {@code zone_recursion_limit}: how far up a zone chain control is looked for. Default 20. */
  public int zoneRecursionLimit() {
    return zoneRecursionLimit;
  }

  /** {@code mud_name}: the game's name ({@code mudname()}). Default {@code TinyMUSH}. */
  public String mudName() {
    return mudName;
  }

  /** {@code dark_sleepers}: disconnected players can't be seen. Default on. */
  public boolean darkSleepers() {
    return darkSleepers;
  }

  /** {@code see_owned_dark}: you see your own DARK objects. Default on. */
  public boolean seeOwnedDark() {
    return seeOwnedDark;
  }

  /**
   * A directive's value as {@code config()} shows it ({@code cf_display}): an {@code int}, {@code
   * bool} or {@code const} directive as a number (booleans {@code 1}/{@code 0}), a {@code string}
   * one as text. {@code null} for a name C doesn't know; a {@link ConfigValue} without a value for
   * one of another kind (C answers those with a permission error). The value is jmush's own where
   * it honors the directive, else what the file set, else C's default.
   */
  public ConfigValue display(String name) {
    ConfigDirective directive = ConfigDirectives.byName(asciiLower(name)).orElse(null);
    if (directive == null) {
      return null;
    }
    String handler = directive.handler();
    boolean numeric =
        handler.equals("cf_int") || handler.equals("cf_bool") || handler.equals("cf_const");
    if (!numeric && !handler.equals("cf_string")) {
      return new ConfigValue(directive, null);
    }
    String key = directive.name();
    String text;
    if (HONORED.contains(key) && !valueOf(key).equals("?")) {
      text = valueOf(key);
    } else if (unhonoredValues.containsKey(key)) {
      text = unhonoredValues.get(key);
    } else {
      text = directive.cDefault();
      if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
        text = text.substring(1, text.length() - 1);
      }
    }
    if (!numeric) {
      return new ConfigValue(directive, text);
    }
    if (handler.equals("cf_bool")) {
      Boolean b = parseBool(text);
      return new ConfigValue(directive, b == null ? "0" : b ? "1" : "0");
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*([+-]?\\d+)").matcher(text);
    return new ConfigValue(directive, m.find() ? m.group(1).replaceFirst("^\\+", "") : "0");
  }

  /** A directive and its displayed value ({@code null}: not a displayable kind). */
  public record ConfigValue(ConfigDirective directive, String value) {}

  /** {@code cf_bool}'s reading without diagnostics; {@code null} if not a boolean word. */
  private static Boolean parseBool(String value) {
    if (value.equals("true")) {
      return true;
    }
    if (value.equals("false")) {
      return false;
    }
    String v = asciiLower(value);
    if (!v.isEmpty()) {
      for (int i = 0; i < BOOL_NAMES.length; i++) {
        if (BOOL_NAMES[i].startsWith(v)) {
          return BOOL_VALUES[i];
        }
      }
    }
    return null;
  }

  /** {@code lock_recursion_limit}: how deep {@code @obj} lock indirection may nest. Default 20. */
  public int lockRecursionLimit() {
    return lockRecursionLimit;
  }

  /**
   * {@code no_ambiguous_match}: an ambiguous object match resolves to one of the candidates instead
   * of failing ("I don't know which one you mean!"). C picks randomly; jmush the last candidate.
   * Default off.
   */
  public boolean noAmbiguousMatch() {
    return noAmbiguousMatch;
  }

  /**
   * {@code text_mode} (jmush only): how text behaves -- see {@link TextMode}. Default {@link
   * TextMode#COMPATIBLE}.
   */
  public TextMode textMode() {
    return textMode;
  }

  /**
   * {@code flag_alias}: lowercase alias to the flag name it was given for (as written, lowercased).
   */
  public Map<String, String> flagAliases() {
    return Collections.unmodifiableMap(flagAliases);
  }

  /** {@code attr_alias}: uppercase alias to the built-in attribute name it was given for. */
  public Map<String, String> attributeAliases() {
    return Collections.unmodifiableMap(attributeAliases);
  }

  /** {@code function_alias}: lowercase alias to the function name it was given for. */
  public Map<String, String> functionAliases() {
    return Collections.unmodifiableMap(functionAliases);
  }

  /** Where a directive (or, for aliases, {@code "flag_alias <alias>"}) was last set. */
  public Optional<Source> sourceOf(String key) {
    return Optional.ofNullable(sources.get(key));
  }

  /** The raw values of directives C knows but jmush doesn't honor yet, by name. */
  public Map<String, String> unhonoredValues() {
    return Collections.unmodifiableMap(unhonoredValues);
  }

  public List<Diagnostic> diagnostics() {
    return Collections.unmodifiableList(diagnostics);
  }

  /** For consumers resolving aliases (e.g. a function alias whose target isn't ported yet). */
  public void report(Diagnostic diagnostic) {
    diagnostics.add(diagnostic);
  }

  /**
   * A human-readable summary of every honored setting -- value, C default, where it was set and C's
   * description -- followed by the diagnostics. For logs and debugging.
   */
  public String describe() {
    StringBuilder out = new StringBuilder();
    for (String name : HONORED) {
      if (name.endsWith("_alias") || name.equals("include")) {
        continue;
      }
      ConfigDirective directive = ConfigDirectives.byName(name).orElse(null);
      out.append(name).append(" = ").append(valueOf(name));
      if (directive != null && !directive.cDefault().isEmpty()) {
        out.append(" (default ").append(directive.cDefault()).append(')');
      }
      sourceOf(name).ifPresent(s -> out.append(" [").append(s).append(']'));
      if (directive != null && !directive.description().isEmpty()) {
        out.append(" -- ").append(directive.description());
      } else if (JMUSH_DIRECTIVES.containsKey(name)) {
        out.append(" -- ").append(JMUSH_DIRECTIVES.get(name));
      }
      out.append('\n');
    }
    out.append(flagAliases.size())
        .append(" flag aliases, ")
        .append(attributeAliases.size())
        .append(" attribute aliases, ")
        .append(functionAliases.size())
        .append(" function aliases\n");
    // directives C knows but jmush doesn't honor yet: one line per directive, with a count --
    // a real config repeats some (e.g. ~250 command "alias" lines); diagnostics() has them all
    Map<String, List<Diagnostic>> unhonored = new LinkedHashMap<>();
    for (Diagnostic diagnostic : diagnostics) {
      if (diagnostic.kind() == Diagnostic.Kind.NOT_HONORED) {
        unhonored.computeIfAbsent(diagnostic.directive(), k -> new ArrayList<>()).add(diagnostic);
      } else {
        out.append(diagnostic).append('\n');
      }
    }
    for (Map.Entry<String, List<Diagnostic>> entry : unhonored.entrySet()) {
      Diagnostic first = entry.getValue().get(0);
      out.append("NOT_HONORED ").append(entry.getKey());
      if (entry.getValue().size() > 1) {
        out.append(" x").append(entry.getValue().size()).append(" (first: ").append(first.detail());
      } else {
        out.append(" (").append(first.detail());
      }
      out.append(", ").append(first.source()).append(")\n");
    }
    return out.toString();
  }

  private String valueOf(String name) {
    return switch (name) {
      case "read_remote_name" -> Boolean.toString(readRemoteName);
      case "read_remote_desc" -> Boolean.toString(readRemoteDesc);
      case "public_flags" -> Boolean.toString(publicFlags);
      case "lattr_default_oldstyle" -> Boolean.toString(lattrOldstyle);
      case "function_invocation_limit" -> Integer.toString(functionInvocationLimit);
      case "function_recursion_limit" -> Integer.toString(functionRecursionLimit);
      case "parent_recursion_limit" -> Integer.toString(parentRecursionLimit);
      case "notify_recursion_limit" -> Integer.toString(notifyRecursionLimit);
      case "no_ambiguous_match" -> Boolean.toString(noAmbiguousMatch);
      case "lock_recursion_limit" -> Integer.toString(lockRecursionLimit);
      case "mud_name" -> mudName;
      case "dark_sleepers" -> Boolean.toString(darkSleepers);
      case "see_owned_dark" -> Boolean.toString(seeOwnedDark);
      case "have_zones" -> Boolean.toString(haveZones);
      case "zone_recursion_limit" -> Integer.toString(zoneRecursionLimit);
      case "stack_limit" -> Integer.toString(stackLimit);
      case "variables_limit" -> Integer.toString(variablesLimit);
      case "structure_limit" -> Integer.toString(structureLimit);
      case "instance_limit" -> Integer.toString(instanceLimit);
      case "text_mode" -> asciiLower(textMode.name());
      default -> "?";
    };
  }

  // --- applying directives (ConfigLoader) ---

  /**
   * {@code cf_set}: applies one directive, recording its source; {@code include} is the loader's.
   */
  void set(String name, String value, Source source) {
    if (JMUSH_DIRECTIVES.containsKey(name)) {
      setJmush(name, value, source);
      return;
    }
    Optional<ConfigDirective> directive = ConfigDirectives.byName(name);
    if (directive.isEmpty()) {
      diagnostics.add(
          Diagnostic.builder()
              .kind(Diagnostic.Kind.UNKNOWN_DIRECTIVE)
              .directive(name)
              .detail(value)
              .source(source)
              .build());
      return;
    }
    switch (name) {
      case "read_remote_name" -> readRemoteName = bool(name, value, source);
      case "read_remote_desc" -> readRemoteDesc = bool(name, value, source);
      case "public_flags" -> publicFlags = bool(name, value, source);
      case "lattr_default_oldstyle" -> lattrOldstyle = bool(name, value, source);
      case "function_invocation_limit" ->
          functionInvocationLimit = integer(name, value, source, functionInvocationLimit);
      case "function_recursion_limit" ->
          functionRecursionLimit = integer(name, value, source, functionRecursionLimit);
      case "parent_recursion_limit" ->
          parentRecursionLimit = integer(name, value, source, parentRecursionLimit);
      case "notify_recursion_limit" ->
          notifyRecursionLimit = integer(name, value, source, notifyRecursionLimit);
      case "no_ambiguous_match" -> noAmbiguousMatch = bool(name, value, source);
      case "lock_recursion_limit" ->
          lockRecursionLimit = integer(name, value, source, lockRecursionLimit);
      case "mud_name" -> mudName = value;
      case "dark_sleepers" -> darkSleepers = bool(name, value, source);
      case "see_owned_dark" -> seeOwnedDark = bool(name, value, source);
      case "have_zones" -> haveZones = bool(name, value, source);
      case "zone_recursion_limit" ->
          zoneRecursionLimit = integer(name, value, source, zoneRecursionLimit);
      case "stack_limit" -> stackLimit = integer(name, value, source, stackLimit);
      case "variables_limit" -> variablesLimit = integer(name, value, source, variablesLimit);
      case "structure_limit" -> structureLimit = integer(name, value, source, structureLimit);
      case "instance_limit" -> instanceLimit = integer(name, value, source, instanceLimit);
      case "flag_alias" -> alias(flagAliases, name, value, source, false);
      case "attr_alias" -> alias(attributeAliases, name, value, source, true);
      case "function_alias" -> alias(functionAliases, name, value, source, false);
      default -> {
        unhonoredValues.put(name, value);
        diagnostics.add(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.NOT_HONORED)
                .directive(name)
                .detail(value.isEmpty() ? directive.get().description() : value)
                .source(source)
                .build());
        sources.put(name, source);
        return;
      }
    }
    sources.put(name, source);
  }

  void includeFailed(String file, Source source) {
    diagnostics.add(
        Diagnostic.builder()
            .kind(Diagnostic.Kind.INCLUDE_FAILED)
            .directive("include")
            .detail(file)
            .source(source)
            .build());
  }

  private static final String[] BOOL_NAMES = {"true", "false", "yes", "no", "1", "0"};
  private static final boolean[] BOOL_VALUES = {true, false, true, false, true, false};

  /** A {@link #JMUSH_DIRECTIVES} entry. */
  private void setJmush(String name, String value, Source source) {
    if (name.equals("text_mode")) {
      String v = asciiLower(value);
      if (v.equals("compatible")) {
        textMode = TextMode.COMPATIBLE;
      } else {
        diagnostics.add(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.INVALID_VALUE)
                .directive(name)
                .detail(
                    v.equals("unicode")
                        ? "unicode isn't implemented yet; staying compatible"
                        : "expected compatible or unicode: " + value)
                .source(source)
                .build());
        return;
      }
    }
    sources.put(name, source);
  }

  /** ASCII-only lowercase, as C's {@code tolower} in the C locale (Java's folds Latin-1 too). */
  static String asciiLower(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      out.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
    }
    return out.toString();
  }

  /** ASCII-only uppercase, as C's {@code toupper} in the C locale ({@code ß} stays {@code ß}). */
  static String asciiUpper(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      out.append(c >= 'a' && c <= 'z' ? (char) (c - 32) : c);
    }
    return out.toString();
  }

  /**
   * {@code cf_bool}: {@code search_nametab} over {@code true}/{@code false}/{@code yes}/{@code
   * no}/{@code 1}/{@code 0}, accepting any non-empty case-insensitive prefix; anything else is
   * false (reported as invalid).
   */
  private boolean bool(String name, String value, Source source) {
    String v = asciiLower(value);
    if (!v.isEmpty()) {
      for (int i = 0; i < BOOL_NAMES.length; i++) {
        if (BOOL_NAMES[i].startsWith(v)) {
          return BOOL_VALUES[i];
        }
      }
    }
    diagnostics.add(
        Diagnostic.builder()
            .kind(Diagnostic.Kind.INVALID_VALUE)
            .directive(name)
            .detail(value + " (read as false)")
            .source(source)
            .build());
    return false;
  }

  /** {@code cf_int}'s {@code sscanf("%d")}: a leading integer; none leaves the value unchanged. */
  private int integer(String name, String value, Source source, int current) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*([+-]?\\d+)").matcher(value);
    if (!m.find()) {
      diagnostics.add(
          Diagnostic.builder()
              .kind(Diagnostic.Kind.INVALID_VALUE)
              .directive(name)
              .detail(value + " (ignored)")
              .source(source)
              .build());
      return current;
    }
    try {
      return Integer.parseInt(m.group(1));
    } catch (NumberFormatException e) {
      diagnostics.add(
          Diagnostic.builder()
              .kind(Diagnostic.Kind.INVALID_VALUE)
              .directive(name)
              .detail(value + " (ignored)")
              .source(source)
              .build());
      return current;
    }
  }

  /**
   * {@code cf_alias}: {@code alias original}, split on spaces, tabs, {@code =} or {@code ,}. The
   * first definition of an alias wins (C's {@code hashadd} refuses duplicates); whether the
   * original exists is checked by the consumer.
   */
  private void alias(
      Map<String, String> table, String name, String value, Source source, boolean upper) {
    String[] parts = value.trim().split("[ \\t=,]+");
    if (parts.length < 2 || parts[0].isEmpty()) {
      diagnostics.add(
          Diagnostic.builder()
              .kind(Diagnostic.Kind.INVALID_VALUE)
              .directive(name)
              .detail("invalid original for alias " + value)
              .source(source)
              .build());
      return;
    }
    String alias = upper ? asciiUpper(parts[0]) : asciiLower(parts[0]);
    String original = upper ? asciiUpper(parts[1]) : asciiLower(parts[1]);
    if (table.putIfAbsent(alias, original) == null) {
      sources.put(name + " " + alias, source);
    } else {
      diagnostics.add(
          Diagnostic.builder()
              .kind(Diagnostic.Kind.ALIAS_PROBLEM)
              .directive(name)
              .detail(alias + " already defined")
              .source(source)
              .build());
    }
  }
}
