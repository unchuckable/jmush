package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.MushConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The built-in commands by name: C's {@code command_htab} -- every command also as {@code
 * __<name>}, plus the config's {@code alias} lines -- and the single-character lead-ins ({@code
 * prefix_cmds}). Only ported commands are in it, so a C built-in jmush lacks falls through to
 * whatever comes after the table in {@code process_command} (a listed divergence until it's
 * ported).
 */
public final class CommandTable {

  /**
   * The characters {@code set_prefix_cmds} looks up as lead-ins. The mailer's {@code -} and {@code
   * ~} are lead-ins only when its module registers them (C: only with {@code have_mailer}).
   */
  private static final String LEADINS = "\":;\\#&-~";

  private final Map<String, CommandEntry> byName;
  private final CommandEntry[] prefixes = new CommandEntry[256];

  private CommandTable(Map<String, CommandEntry> byName) {
    this.byName = byName;
    refreshPrefixes();
  }

  private void refreshPrefixes() {
    for (int i = 0; i < LEADINS.length(); i++) {
      char c = LEADINS.charAt(i);
      prefixes[c] = byName.get(String.valueOf(c));
    }
  }

  /** The table of {@code commands} (in C's insertion order: first name wins), no aliases. */
  public static CommandTable of(List<CommandEntry> commands) {
    Map<String, CommandEntry> byName = new HashMap<>();
    for (CommandEntry entry : commands) {
      byName.putIfAbsent(entry.name(), entry);
      byName.putIfAbsent("__" + entry.name(), entry);
    }
    return new CommandTable(byName);
  }

  /**
   * {@link #of}, plus {@code config}'s command aliases ({@code cf_cmd_alias}): a plain alias is
   * another name for the same command; {@code alias name cmd/switch} makes a command that always
   * has that switch. An alias whose command or switch isn't there (not ported yet, or misspelled)
   * is reported on the config.
   */
  public static CommandTable of(List<CommandEntry> commands, MushConfig config) {
    Map<String, CommandEntry> byName = new HashMap<>(of(commands).byName);
    List<MushConfig.HelpFileLine> helpFiles = config.helpFiles();
    for (int i = 0; i < helpFiles.size(); i++) {
      MushConfig.HelpFileLine line = helpFiles.get(i);
      if (byName.containsKey(line.command())) {
        // C repoints the built-in to do_help, with the built-in's key as the file number
        config.report(
            MushConfig.Diagnostic.builder()
                .kind(MushConfig.Diagnostic.Kind.INVALID_VALUE)
                .directive(line.raw() ? "raw_helpfile" : "helpfile")
                .detail(line.command() + " is a built-in command (the built-in stays)")
                .source(line.source())
                .build());
      } else {
        byName.put(line.command(), HelpCommands.entry(line, i));
      }
    }
    for (MushConfig.AccessLine line : config.commandAccess()) {
      access(byName, line.value(), detail -> reportAccess(config, line, detail));
    }
    for (Map.Entry<String, String> alias : config.commandAliases().entrySet()) {
      String original = alias.getValue();
      int slash = original.indexOf('/');
      CommandEntry target = byName.get(slash < 0 ? original : original.substring(0, slash));
      String problem = null;
      CommandEntry added = target;
      if (target == null) {
        problem = "command not implemented in jmush (yet)";
      } else if (slash >= 0) {
        String switchName = original.substring(slash + 1);
        Switch sw = target.findSwitch(switchName);
        if (sw == null) {
          problem = "no switch " + switchName;
        } else {
          added = switchAlias(alias.getKey(), target, sw);
        }
      }
      if (problem != null) {
        config.report(
            MushConfig.Diagnostic.builder()
                .kind(MushConfig.Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("alias")
                .detail(alias.getKey() + " -> " + original + ": " + problem)
                .source(config.sourceOf("alias " + alias.getKey()).orElse(null))
                .build());
      } else {
        byName.putIfAbsent(alias.getKey(), added);
      }
    }
    return new CommandTable(byName);
  }

  /**
   * {@code cf_access} while running ({@code @admin access}): as at startup, C's messages told to
   * {@code tell}. Returns C's status: 0, 1 (some names unknown) or -1.
   */
  public int access(String value, Consumer<String> tell) {
    int status = access(byName, value, tell);
    refreshPrefixes();
    return status;
  }

  /**
   * {@code cf_cmd_alias} while running ({@code @admin alias}): {@code <alias> <command>} or {@code
   * <alias> <command>/<switch>} (the switch one the setter may use), split on spaces, tabs, {@code
   * =} and {@code ,}; a name already in the table stays as it is (C's {@code hashadd}). C's
   * messages told to {@code tell}; C's status.
   */
  public int alias(String value, Predicate<Switch> mayUse, Consumer<String> tell) {
    List<String> words = new ArrayList<>();
    for (String part : ALIAS_SEPARATORS.split(value)) {
      if (!part.isEmpty()) {
        words.add(part);
      }
    }
    String alias = words.isEmpty() ? "(null)" : words.get(0);
    if (words.size() < 2) {
      tell.accept("Invalid original for alias " + alias);
      return -1;
    }
    if (alias.startsWith("__")) {
      tell.accept("Alias " + alias + " would cause @addcommand conflict");
      return -1;
    }
    String original = words.get(1);
    int slash = original.indexOf('/');
    if (slash < 0) {
      CommandEntry target = byName.get(original);
      if (target == null) {
        tell.accept("Entry " + original + " not found");
        return -1;
      }
      byName.putIfAbsent(alias, target);
    } else {
      String name = original.substring(0, slash);
      String switchName = original.substring(slash + 1);
      CommandEntry target = byName.get(name);
      if (target == null) {
        tell.accept("Command " + name + " not found");
        return -1;
      }
      Switch sw = null;
      for (Switch candidate : target.switches()) {
        if (candidate.matches(switchName) && mayUse.test(candidate)) {
          sw = candidate;
          break;
        }
      }
      if (sw == null) {
        tell.accept("Switch " + switchName + " not found");
        return -1;
      }
      byName.putIfAbsent(alias, switchAlias(alias, target, sw));
    }
    refreshPrefixes();
    return 0;
  }

  /** {@code cf_cmd_alias}'s switch form: a command that always has {@code sw}. */
  private static CommandEntry switchAlias(String alias, CommandEntry target, Switch sw) {
    int key = (target.key() | sw.bits()) & ~Switch.MULTIPLE;
    if (!sw.isMultiple()) {
      key |= Switch.GOT_UNIQUE;
    }
    return new CommandEntry(
        alias,
        target.switches(),
        target.perms() | sw.perms(),
        key,
        target.callSequence(),
        target.handler());
  }

  private static final Pattern ALIAS_SEPARATORS = Pattern.compile("[ \\t=,]+");

  /**
   * {@code cf_access}: changes a command's permissions -- or, for {@code cmd/switch}, the switch's
   * ({@code cf_ntab_access}) -- everywhere the table holds that command. Commands and names not
   * found go to {@code tell}, with C's messages; the names found are applied all the same. Returns
   * C's status ({@code cf_status_from_succfail}).
   */
  private static int access(Map<String, CommandEntry> byName, String value, Consumer<String> tell) {
    int i = 0;
    while (i < value.length() && !CLocale.isSpace(value.charAt(i)) && value.charAt(i) != '/') {
      i++;
    }
    String name = value.substring(0, i);
    boolean forSwitch = i < value.length() && value.charAt(i) == '/';
    String rest = i < value.length() ? value.substring(i + 1) : "";
    CommandEntry target = byName.get(name);
    if (target == null) {
      tell.accept("Command " + name + " not found");
      return -1;
    }
    int[] failures = {0};
    Consumer<String> unknown =
        entry -> {
          failures[0]++;
          tell.accept("Entry " + entry + " not found");
        };
    CommandEntry changed;
    String bits;
    if (forSwitch) {
      int end = 0;
      while (end < rest.length() && !CLocale.isSpace(rest.charAt(end))) {
        end++;
      }
      String switchName = rest.substring(0, end);
      bits = rest.substring(CLocale.skipSpace(rest, end));
      List<Switch> switches = new ArrayList<>(target.switches());
      int found = -1;
      for (int k = 0; k < switches.size() && found < 0; k++) {
        Switch sw = switches.get(k);
        if (CommandAccess.minmatch(switchName, sw.name(), sw.minLength())) {
          found = k;
        }
      }
      if (found < 0) {
        tell.accept("Entry " + switchName + " not found");
        return -1;
      }
      Switch sw = switches.get(found);
      switches.set(
          found,
          new Switch(
              sw.name(),
              sw.minLength(),
              CommandAccess.modifyBits(sw.perms(), bits, unknown),
              sw.key()));
      changed =
          new CommandEntry(
              target.name(),
              switches,
              target.perms(),
              target.key(),
              target.callSequence(),
              target.handler());
    } else {
      bits = rest.substring(CLocale.skipSpace(rest, 0));
      changed =
          new CommandEntry(
              target.name(),
              target.switches(),
              CommandAccess.modifyBits(target.perms(), bits, unknown),
              target.key(),
              target.callSequence(),
              target.handler());
    }
    byName.replaceAll((key, entry) -> entry == target ? changed : entry);
    int successes = tokens(bits) - failures[0];
    if (successes > 0) {
      return failures[0] == 0 ? 0 : 1;
    }
    if (failures[0] == 0) {
      tell.accept("Nothing to set");
    }
    return -1;
  }

  /** How many space- or tab-separated words {@code text} has ({@code strtok(" \t")}). */
  private static int tokens(String text) {
    int count = 0;
    boolean in = false;
    for (int i = 0; i < text.length(); i++) {
      boolean separator = text.charAt(i) == ' ' || text.charAt(i) == '\t';
      if (!separator && !in) {
        count++;
      }
      in = !separator;
    }
    return count;
  }

  private static void reportAccess(MushConfig config, MushConfig.AccessLine line, String detail) {
    config.report(
        MushConfig.Diagnostic.builder()
            .kind(MushConfig.Diagnostic.Kind.INVALID_VALUE)
            .directive("access")
            .detail(line.value() + ": " + detail)
            .source(line.source())
            .build());
  }

  /**
   * A table with the same commands that {@link #access} and {@link #alias} change independently of
   * this one (for a test's game of its own).
   */
  public CommandTable copy() {
    return new CommandTable(new HashMap<>(byName));
  }

  /**
   * How many names the table has ({@code command_htab}'s entries: aliases and {@code __} forms).
   */
  public int size() {
    return byName.size();
  }

  /** {@code hashfind(name, &command_htab)}: exact, case-sensitive (typed names are lowercased). */
  public CommandEntry lookup(String name) {
    return byName.get(name);
  }

  /** {@code prefix_cmds[c]}: the lead-in command for a line starting with {@code c}, or null. */
  public CommandEntry prefix(char c) {
    return c < prefixes.length ? prefixes[c] : null;
  }
}
