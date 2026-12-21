package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.ModifyBits;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DefaultFlags;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * {@code conf.c}'s {@code do_admin}: {@code @admin}, which changes the configuration while the game
 * runs -- {@code cf_set} with each directive's own handler (see {@link MushConfig#setAtRuntime}).
 * The directives whose tables live outside the configuration are handled here: {@code access} and
 * {@code alias} (the command table), {@code flag_alias}, {@code attr_alias} and {@code
 * function_alias} ({@code cf_alias}), and {@code config_access}/{@code config_read_access} ({@code
 * cf_cf_access}), whose file lines {@link #applyConfigAccess} applies at startup.
 */
public final class AdminCommands {

  private static final Pattern ALIAS_SEPARATORS = Pattern.compile("[ \\t=,]+");

  private AdminCommands() {
    // command provider, do not instantiate
  }

  /**
   * {@code @admin <directive>=<value>}: the directive's exact (lowercase) name, refused unless the
   * player may set it ({@code conftable}'s {@code flags}, changed by {@code config_access}); "Set."
   * unless the handler failed or the player is QUIET.
   */
  @MushCommand(
      name = "@admin",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  private static void admin(
      ExecutionContext ctx, MushObject player, Database db, String directive, String value) {
    MushConfig config = db.config();
    String name = directive == null ? "" : directive;
    String text = value == null ? "" : value;
    Consumer<String> tell = message -> Notify.notify(ctx, player, message);
    if (!config.isDirective(name)) {
      tell.accept("Config directive " + name + " not found");
      return;
    }
    if (!CommandAccess.check(db, player, config.setPermissions(name))) {
      tell.accept(Matching.NOPERM_MESSAGE);
      return;
    }
    MushConfig.Source source = new MushConfig.Source("@admin by #" + player.getDbRef().number(), 0);
    CommandProcessor processor = db.extension(CommandProcessor.class);
    CommandTable table = processor == null ? null : processor.table();
    int status =
        switch (name) {
          case "attr_access",
                  "attr_cmd_access",
                  "flag_access",
                  "function_access",
                  "list_access",
                  "logout_cmd_access",
                  "power_access",
                  "user_attr_access" ->
              table == null
                  ? -1
                  : AccessDirectives.apply(name, text, db, ctx.parser(), table, tell);
          case "access" -> table == null ? -1 : table.access(text, tell);
          case "alias" ->
              table == null
                  ? -1
                  : table.alias(text, sw -> CommandAccess.check(db, player, sw.perms()), tell);
          case "flag_alias" -> flagAlias(db, text, tell);
          case "attr_alias" -> attributeAlias(db, text, tell);
          case "function_alias" -> functionAlias(ctx, text, tell);
          case "logout_cmd_alias" -> logoutAlias(config, text, source, tell);
          case "config_access" -> configAccess(db, player, text, false, tell);
          case "config_read_access" -> configAccess(db, player, text, true, tell);
          case "player_flags" -> db.setDefaultFlags(DefaultFlags.PLAYER, text, tell);
          case "room_flags" -> db.setDefaultFlags(DefaultFlags.ROOM, text, tell);
          case "exit_flags" -> db.setDefaultFlags(DefaultFlags.EXIT, text, tell);
          case "thing_flags" -> db.setDefaultFlags(DefaultFlags.THING, text, tell);
          case "robot_flags" -> db.setDefaultFlags(DefaultFlags.ROBOT, text, tell);
          case "stripped_flags" -> db.setDefaultFlags(DefaultFlags.STRIPPED, text, tell);
          default -> config.setAtRuntime(name, text, source, tell);
        };
    if (status >= 0) {
      GameLog.at(config, LogCategory.CONFIG_CHANGES)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("directive", name)
          .addKeyValue("value", text)
          .log("@admin");
    }
    if (status >= 0 && !player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, "Set.");
    }
  }

  /** {@code cf_alias}'s two words, split by {@code strtok(" \t=,")}; fewer than two told. */
  private static String[] aliasWords(String value, Consumer<String> tell) {
    List<String> words = new ArrayList<>();
    for (String part : ALIAS_SEPARATORS.split(value)) {
      if (!part.isEmpty()) {
        words.add(part);
      }
    }
    if (words.size() < 2) {
      tell.accept("Invalid original for alias " + (words.isEmpty() ? "(null)" : words.get(0)));
      return null;
    }
    return new String[] {words.get(0), words.get(1)};
  }

  /**
   * {@code flag_alias} at runtime: the original looked up lowercased (C's {@code flags_htab} keys),
   * "Flag X not found" with it uppercased (C's second try) if it isn't a flag; -1 without a word if
   * the alias is taken.
   */
  private static int flagAlias(Database db, String value, Consumer<String> tell) {
    String[] words = aliasWords(value, tell);
    if (words == null) {
      return -1;
    }
    Optional<Flag> flag = db.flagByName(CLocale.toLower(words[1]));
    if (flag.isEmpty()) {
      tell.accept("Flag " + CLocale.toUpper(words[1]) + " not found");
      return -1;
    }
    return db.addFlagAlias(words[0], flag.get()) ? 0 : -1;
  }

  /**
   * {@code attr_alias} at runtime: the original must be a built-in attribute or an earlier alias
   * ({@code attr_name_htab}, uppercase); else "Attribute X not found".
   */
  private static int attributeAlias(Database db, String value, Consumer<String> tell) {
    String[] words = aliasWords(value, tell);
    if (words == null) {
      return -1;
    }
    String original = CLocale.toUpper(words[1]);
    AttributeDefinition target = db.attributes().builtinOrAlias(original);
    if (target == null) {
      tell.accept("Attribute " + original + " not found");
      return -1;
    }
    return db.attributes().addAlias(CLocale.toUpper(words[0]), original) ? 0 : -1;
  }

  /**
   * {@code function_alias} at runtime: the original must be a built-in function or an earlier alias
   * ({@code func_htab}, not {@code @function}s); else "Function X not found". The parse cache is
   * dropped, since texts parsed before may have read the new name as plain text.
   */
  private static int functionAlias(ExecutionContext ctx, String value, Consumer<String> tell) {
    String[] words = aliasWords(value, tell);
    if (words == null) {
      return -1;
    }
    FunctionRegistry functions = ctx.parser().functions();
    FunctionRegistry.FunctionEntry target = functions.builtin(words[1]);
    if (target == null) {
      tell.accept("Function " + CLocale.toUpper(words[1]) + " not found");
      return -1;
    }
    if (!functions.addAlias(words[0], target)) {
      return -1;
    }
    ctx.parser().clearCache();
    return 0;
  }

  /** {@code logout_cmdtable}'s names, as {@code init_logout_cmdtab} hashes them. */
  private static final java.util.Set<String> LOGGED_OUT_COMMANDS =
      java.util.Set.of(
          "DOING",
          "LOGOUT",
          "OUTPUTPREFIX",
          "OUTPUTSUFFIX",
          "QUIT",
          "SESSION",
          "WHO",
          "PUEBLOCLIENT",
          "INFO");

  /**
   * {@code logout_cmd_alias} at runtime: the original must be a logged-out command ("Logged-out
   * command X not found"); the alias is only recorded -- the server's logged-out table is fixed (a
   * listed divergence).
   */
  private static int logoutAlias(
      MushConfig config, String value, MushConfig.Source source, Consumer<String> tell) {
    String[] words = aliasWords(value, tell);
    if (words == null) {
      return -1;
    }
    if (!LOGGED_OUT_COMMANDS.contains(CLocale.toUpper(words[1]))) {
      tell.accept("Logged-out command " + CLocale.toUpper(words[1]) + " not found");
      return -1;
    }
    return config.setAtRuntime("logout_cmd_alias", value, source, tell);
  }

  /**
   * {@code cf_cf_access}: {@code <directive> <permission names>} changes who may set ({@code read}
   * false) or read the directive -- refused with "Permission denied." for a static one -- through
   * {@code cf_modify_bits} over {@code access_nametab}. {@code player} is {@code null} at startup.
   */
  private static int configAccess(
      Database db, MushObject player, String value, boolean read, Consumer<String> tell) {
    MushConfig config = db.config();
    int i = 0;
    while (i < value.length() && !CLocale.isSpace(value.charAt(i))) {
      i++;
    }
    String name = value.substring(0, i);
    String names = i < value.length() ? value.substring(i + 1) : "";
    // only C's own directives are in conftable
    if (com.github.unchuckable.jmush.config.ConfigDirectives.byName(name).isEmpty()) {
      tell.accept("Config directive " + name + " not found");
      return -1;
    }
    if ((config.setPermissions(name) & CommandAccess.STATIC) != 0) {
      tell.accept(Matching.NOPERM_MESSAGE);
      return -1;
    }
    int current = read ? config.readPermissions(name) : config.setPermissions(name);
    ModifyBits.Result result = CommandAccess.modifyBits(current, names, tell);
    config.changePermissions(name, read, result.bits());
    return result.status();
  }

  /**
   * The file's {@code config_access} and {@code config_read_access} lines, in order; what C would
   * log is reported on the configuration.
   */
  public static void applyConfigAccess(Database db) {
    MushConfig config = db.config();
    for (MushConfig.ConfigAccessLine line : config.configAccess()) {
      configAccess(
          db,
          null,
          line.value(),
          line.read(),
          detail ->
              config.report(
                  MushConfig.Diagnostic.builder()
                      .kind(MushConfig.Diagnostic.Kind.INVALID_VALUE)
                      .directive(line.read() ? "config_read_access" : "config_access")
                      .detail(line.value() + ": " + detail)
                      .source(line.source())
                      .build()));
    }
  }
}
