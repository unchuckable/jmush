package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.ModifyBits;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Connections.LoggedOutCommand;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.function.Consumer;

/**
 * The directives that change who may use what outside the command table's own {@code access}:
 * {@code attr_access}, {@code attr_cmd_access}, {@code flag_access}, {@code function_access},
 * {@code list_access}, {@code logout_cmd_access}, {@code power_access} and {@code user_attr_access}
 * -- from the configuration file ({@link #applyAll}) or {@code @admin} ({@link #apply}, whose
 * result is C's status).
 *
 * <p>{@code flag_access} and {@code power_access} without a permission crash C ({@code strcmp} of a
 * null pointer); here they fail like an unknown one.
 */
public final class AccessDirectives {

  static final Set<String> NAMES = MushConfig.TABLE_ACCESS_DIRECTIVES;

  private static final AttributeFlag[] ATTRIBUTE_FLAGS = AttributeFlag.values();

  /**
   * Someone with no flags, powers or owner: a connection that isn't logged in (C's {@code #-1}).
   */
  private static final MushObject NOBODY = new MushObject();

  /** A game's {@code list_names} and {@code logout_cmdtable}, with their changed permissions. */
  private static final class Tables {
    final List<Switch> listOptions = new ArrayList<>(ListCommands.OPTIONS);
    final List<Switch> loggedOut =
        new ArrayList<>(
            List.of(
                Switch.of("DOING", 5, 0),
                Switch.of("LOGOUT", 6, 0),
                Switch.of("OUTPUTPREFIX", 12, 0),
                Switch.of("OUTPUTSUFFIX", 12, 0),
                Switch.of("QUIT", 4, 0),
                Switch.of("SESSION", 7, 0),
                Switch.of("WHO", 3, 0),
                Switch.of("PUEBLOCLIENT", 12, 0),
                Switch.of("INFO", 4, 0)));

    /** {@code logout_cmd_htab}: the commands by exact name, {@code logout_cmd_alias}es included. */
    final Map<String, LoggedOutCommand> loggedOutNames = new HashMap<>();

    Tables(MushConfig config) {
      for (LoggedOutCommand command : LoggedOutCommand.values()) {
        loggedOutNames.put(command.name(), command);
      }
      config
          .loggedOutAliases()
          .forEach(
              (alias, original) -> {
                LoggedOutCommand command = loggedOutNames.get(original);
                if (command == null || loggedOutNames.putIfAbsent(alias, command) != null) {
                  config.report(
                      MushConfig.Diagnostic.builder()
                          .kind(MushConfig.Diagnostic.Kind.ALIAS_PROBLEM)
                          .directive("logout_cmd_alias")
                          .detail(
                              alias
                                  + " -> "
                                  + original
                                  + ": unknown logged-out command, or name taken")
                          .source(config.sourceOf("logout_cmd_alias " + alias).orElse(null))
                          .build());
                }
              });
    }

    static Tables of(Database db) {
      Tables tables = db.extension(Tables.class);
      if (tables == null) {
        tables = new Tables(db.config());
        db.setExtension(Tables.class, tables);
      }
      return tables;
    }
  }

  private AccessDirectives() {}

  /** {@code list_names}. */
  static List<Switch> listOptions(Database db) {
    return Tables.of(db).listOptions;
  }

  /** {@code logout_cmdtable}. */
  static List<Switch> loggedOutCommands(Database db) {
    return Tables.of(db).loggedOut;
  }

  /** The command a connection that isn't logged in means by {@code name} (exact case), or null. */
  public static LoggedOutCommand loggedOutCommand(Database db, String name) {
    return Tables.of(db).loggedOutNames.get(name);
  }

  /** {@code logout_cmd_alias} at runtime: whether {@code alias} wasn't taken. */
  static boolean addLoggedOutAlias(Database db, String alias, LoggedOutCommand command) {
    return Tables.of(db).loggedOutNames.putIfAbsent(alias, command) == null;
  }

  /** How many names the logged-out commands have. */
  static int loggedOutNames(Database db) {
    return Tables.of(db).loggedOutNames.size();
  }

  /** Whether a connection that isn't logged in may use {@code command} (uppercase). */
  public static boolean mayUseLoggedOut(Database db, String command) {
    for (Switch entry : Tables.of(db).loggedOut) {
      if (entry.name().equals(command)) {
        return entry.perms() == 0
            || ((entry.perms() & CommandAccess.PLAYER) == 0
                && CommandAccess.check(db, NOBODY, entry.perms()));
      }
    }
    return true;
  }

  /** The file's lines, in order; what C would log is reported on the configuration. */
  public static void applyAll(Database db, MushcodeParser parser, CommandTable table) {
    MushConfig config = db.config();
    Tables.of(db); // reports bad aliases now, not when first needed
    for (MushConfig.TableAccessLine line : config.tableAccess()) {
      apply(
          line.directive(),
          line.value(),
          db,
          parser,
          table,
          detail ->
              config.report(
                  MushConfig.Diagnostic.builder()
                      .kind(MushConfig.Diagnostic.Kind.INVALID_VALUE)
                      .directive(line.directive())
                      .detail(line.value() + ": " + detail)
                      .source(line.source())
                      .build()));
    }
  }

  /** One directive ({@link #NAMES}): C's messages told to {@code tell}, C's status returned. */
  static int apply(
      String directive,
      String value,
      Database db,
      MushcodeParser parser,
      CommandTable table,
      Consumer<String> tell) {
    return switch (directive) {
      case "attr_access" -> attribute(db, value, tell);
      case "attr_cmd_access" -> attributeCommands(table, value, tell);
      case "flag_access" -> flag(db, value, tell);
      case "power_access" -> power(db, value, tell);
      case "function_access" -> function(db, parser, value, tell);
      case "list_access" -> nameTable(Tables.of(db).listOptions, value, tell);
      case "logout_cmd_access" -> nameTable(Tables.of(db).loggedOut, value, tell);
      case "user_attr_access" -> {
        Set<AttributeFlag> flags = copy(db.attributes().newFlags());
        int status = attributeFlags(flags, value, tell);
        db.attributes().setNewFlags(flags);
        yield status;
      }
      default -> throw new IllegalArgumentException(directive);
    };
  }

  private static Set<AttributeFlag> copy(Set<AttributeFlag> flags) {
    Set<AttributeFlag> copy = EnumSet.noneOf(AttributeFlag.class);
    copy.addAll(flags);
    return copy;
  }

  /** {@code cf_modify_bits} over {@code attraccess_nametab}. */
  private static int attributeFlags(Set<AttributeFlag> flags, String names, Consumer<String> tell) {
    return ModifyBits.forEachWord(
        names,
        (name, clear) -> {
          Switch entry = Switch.find(AttributeCommands.DEFINITION_FLAG_NAMES, name);
          if (entry == null) {
            return false;
          }
          AttributeFlag flag = ATTRIBUTE_FLAGS[entry.key()];
          if (clear) {
            flags.remove(flag);
          } else {
            flags.add(flag);
          }
          return true;
        },
        tell);
  }

  /** The first word of {@code value} and, after the whitespace, the rest. */
  private static String[] nameAndRest(String value) {
    int end = CLocale.skipNonSpace(value, 0);
    return new String[] {value.substring(0, end), value.substring(CLocale.skipSpace(value, end))};
  }

  /**
   * {@code cf_attr_access}. C finds a user-defined attribute too, but changes only the copy {@code
   * atr_str} made of it.
   */
  private static int attribute(Database db, String value, Consumer<String> tell) {
    String[] parts = nameAndRest(value);
    Optional<AttributeDefinition> found = db.attributes().byName(parts[0]);
    if (found.isEmpty()) {
      tell.accept("Attribute " + parts[0] + " not found");
      return -1;
    }
    AttributeDefinition definition = found.get();
    Set<AttributeFlag> flags = copy(definition.flags());
    int status = attributeFlags(flags, parts[1], tell);
    if (db.attributes().builtinOrAlias(parts[0]) == definition) {
      db.attributes().setBuiltinFlags(definition, flags);
    }
    return status;
  }

  /**
   * {@code cf_acmd_access}: every built-in attribute's {@code @<attribute>} command, stopping (that
   * one unchanged) at the first failure. C splits the names in place, so commands after the first
   * see only the first name.
   */
  private static int attributeCommands(CommandTable table, String value, Consumer<String> tell) {
    String names = value;
    for (AttributeDefinition attribute : ListCommands.ATTRIBUTE_ORDER) {
      String command = "@" + CLocale.toLower(attribute.name());
      CommandEntry entry = table.lookup(command);
      if (entry == null) {
        continue;
      }
      if (CommandAccess.modifyBits(entry.perms(), names, tell).status() != ModifyBits.SUCCESS) {
        return -1;
      }
      table.access(command + " " + names, message -> {});
      names = new StringTokenizer(names, " \t").nextToken();
    }
    return 0;
  }

  /** {@code cf_flag_access}: only a flag without rules of its own can be changed. */
  private static int flag(Database db, String value, Consumer<String> tell) {
    StringTokenizer words = new StringTokenizer(value, " \t=,");
    if (!words.hasMoreTokens()) {
      return -1;
    }
    String name = words.nextToken();
    Optional<Flag> flag = db.flagByName(name);
    if (flag.isEmpty()) {
      tell.accept("No such flag " + name + " not found");
      return -1;
    }
    switch (db.setterOf(flag.get())) {
      case ANY, WIZ_ROYALTY, WIZARD, GOD, RESTRICT_PLAYER, PRIVILEGED -> {}
      default -> {
        return -1; // C only logs "Cannot change access for flag"
      }
    }
    Flag.Setter setter = setter("Flag", words, tell);
    if (setter == null) {
      return -1;
    }
    db.setSetter(flag.get(), setter);
    return 0;
  }

  /** {@code cf_power_access}. */
  private static int power(Database db, String value, Consumer<String> tell) {
    StringTokenizer words = new StringTokenizer(value, " \t=,");
    if (!words.hasMoreTokens()) {
      return -1;
    }
    String name = words.nextToken();
    Optional<Power> power = Power.forName(name);
    if (power.isEmpty()) {
      tell.accept("No such power " + name + " not found");
      return -1;
    }
    Flag.Setter setter = setter("Power", words, tell);
    if (setter == null) {
      return -1;
    }
    db.setSetter(power.get(), setter);
    return 0;
  }

  private static Flag.Setter setter(String kind, StringTokenizer words, Consumer<String> tell) {
    String name = words.hasMoreTokens() ? words.nextToken() : "(null)";
    switch (name) {
      case "any" -> {
        return Flag.Setter.ANY;
      }
      case "wizard" -> {
        return Flag.Setter.WIZARD;
      }
      case "god" -> {
        return Flag.Setter.GOD;
      }
      case "restrict_player" -> {
        return Flag.Setter.RESTRICT_PLAYER;
      }
      case "privileged" -> {
        return Flag.Setter.PRIVILEGED;
      }
      case "royalty" -> {
        return Flag.Setter.WIZ_ROYALTY;
      }
      default -> {
        tell.accept(kind + " access " + name + " not found");
        return null;
      }
    }
  }

  /** {@code cf_func_access}: a built-in function or an {@code @function}, not an alias. */
  private static int function(
      Database db, MushcodeParser parser, String value, Consumer<String> tell) {
    String[] parts = nameAndRest(value);
    FunctionRegistry functions = parser.functions();
    Integer current = functions.permissions(parts[0], CommandAccess.WIZARD);
    if (current == null) {
      tell.accept("Function " + parts[0] + " not found");
      return -1;
    }
    ModifyBits.Result result = CommandAccess.modifyBits(current, parts[1], tell);
    int changed = result.bits();
    if (changed != current) {
      functions.setPermissions(
          parts[0],
          changed,
          changed == 0
              ? null
              : ctx -> CommandAccess.check(ctx.database(), ctx.getExecutor(), changed));
      parser.clearCache();
    }
    return result.status();
  }

  /** {@code cf_ntab_access}. */
  private static int nameTable(List<Switch> table, String value, Consumer<String> tell) {
    String[] parts = nameAndRest(value);
    int i = Switch.indexIn(table, parts[0]);
    if (i < 0) {
      tell.accept("Entry " + parts[0] + " not found");
      return ModifyBits.FAILURE;
    }
    Switch entry = table.get(i);
    ModifyBits.Result result = CommandAccess.modifyBits(entry.perms(), parts[1], tell);
    table.set(i, new Switch(entry.name(), entry.minLength(), result.bits(), entry.key()));
    return result.status();
  }
}
