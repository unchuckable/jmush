package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The built-in commands by name: C's {@code command_htab} -- every command also as {@code
 * __<name>}, plus the config's {@code alias} lines -- and the single-character lead-ins ({@code
 * prefix_cmds}). Only ported commands are in it, so a C built-in jmush lacks falls through to
 * whatever comes after the table in {@code process_command} (a listed divergence until it's
 * ported).
 */
public final class CommandTable {

  /**
   * The characters {@code set_prefix_cmds} looks up as lead-ins (mail's {@code -}/{@code ~} aside).
   */
  private static final String LEADINS = "\":;\\#&";

  private final Map<String, CommandEntry> byName;
  private final CommandEntry[] prefixes = new CommandEntry[256];

  private CommandTable(Map<String, CommandEntry> byName) {
    this.byName = byName;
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
        Switch sw =
            target.switches().stream().filter(s -> s.matches(switchName)).findFirst().orElse(null);
        if (sw == null) {
          problem = "no switch " + switchName;
        } else {
          int key = (target.key() | sw.key()) & ~Switch.MULTIPLE;
          if ((sw.key() & Switch.MULTIPLE) == 0) {
            key |= Switch.GOT_UNIQUE;
          }
          added =
              new CommandEntry(
                  alias.getKey(),
                  target.switches(),
                  target.perms() | sw.perms(),
                  key,
                  target.callSequence(),
                  target.handler());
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

  /** {@code hashfind(name, &command_htab)}: exact, case-sensitive (typed names are lowercased). */
  public CommandEntry lookup(String name) {
    return byName.get(name);
  }

  /** {@code prefix_cmds[c]}: the lead-in command for a line starting with {@code c}, or null. */
  public CommandEntry prefix(char c) {
    return c < prefixes.length ? prefixes[c] : null;
  }
}
