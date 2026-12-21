package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.PatchAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What production's local patches ({@link ProductionPatch}) add to the command table: switches
 * ({@code ATTRIB_WILDCARDS}' {@code @attribute/setaccess}, {@code DECOMPILE_DB}'s {@code
 * @decompile/db}) and the {@code @}-commands of their built-in attributes ({@link PatchAttributes}).
 * Only with each patch switched on: off, the switch is unrecognized and the command unknown, as on
 * vanilla. Applied by {@link CommandTable#of(List, MushConfig)} before the config's {@code access}
 * and {@code alias} lines, which can then name them.
 */
final class PatchCommands {

  private PatchCommands() {
    // static holder class, do not instantiate
  }

  static void apply(Map<String, CommandEntry> byName, MushConfig config) {
    if (config.patchEnabled(ProductionPatch.ATTRIB_WILDCARDS)) {
      addSwitch(byName, "@attribute", AttributeCommands.SETACCESS_SWITCH);
    }
    if (config.patchEnabled(ProductionPatch.DECOMPILE_DB)) {
      addSwitch(byName, "@decompile", ExamineCommands.DB_SWITCH);
    }
    for (AttributeDefinition attribute : PatchAttributes.enabled(config)) {
      CommandEntry entry = SetCommands.attributeCommand(attribute);
      // a built-in command of that name would win, as for C's attribute commands
      byName.putIfAbsent(entry.name(), entry);
      byName.putIfAbsent("__" + entry.name(), entry);
    }
  }

  /** {@code sw} appended to the switch table of {@code name} (and its {@code __} form). */
  private static void addSwitch(Map<String, CommandEntry> byName, String name, Switch sw) {
    CommandEntry entry = byName.get(name);
    if (entry == null) {
      return;
    }
    List<Switch> switches = new ArrayList<>(entry.switches());
    switches.add(sw);
    CommandEntry patched = entry.withSwitches(List.copyOf(switches));
    for (String key : new String[] {name, "__" + name}) {
      if (byName.get(key) == entry) {
        byName.put(key, patched);
      }
    }
  }
}
