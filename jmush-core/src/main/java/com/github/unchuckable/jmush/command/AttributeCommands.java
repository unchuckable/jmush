package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeTable;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code db.c}'s {@code do_attribute}: {@code @attribute}, managing user-defined attribute names --
 * their definition flags ({@code /access}), names ({@code /rename}), existence ({@code /delete})
 * and what they are ({@code /info}). Built-in attributes and aliases are never found (C's {@code
 * vattr_find}).
 */
public final class AttributeCommands {

  static final int ATTRIB_ACCESS = 1;
  static final int ATTRIB_RENAME = 2;
  static final int ATTRIB_DELETE = 4;
  static final int ATTRIB_INFO = 8;

  /** {@code /setaccess} ({@code ATTRIB_WILDCARDS}; the switch exists only with the patch on). */
  static final int ATTRIB_SETACCESS = 16;

  /** The {@code /setaccess} switch {@code ATTRIB_WILDCARDS} adds ({@link PatchCommands}). */
  static final Switch SETACCESS_SWITCH =
      new Switch("setaccess", 1, CommandAccess.GOD, ATTRIB_SETACCESS);

  /**
   * {@code attraccess_nametab}, in C's order (which {@code /info} lists in): the key is the {@link
   * AttributeFlag}'s ordinal.
   */
  static final List<Switch> DEFINITION_FLAG_NAMES =
      List.of(
          Switch.of("const", 1, AttributeFlag.CONST.ordinal()),
          new Switch("dark", 2, CommandAccess.WIZARD, AttributeFlag.DARK.ordinal()),
          new Switch("deleted", 2, CommandAccess.WIZARD, AttributeFlag.DELETED.ordinal()),
          Switch.of("god", 1, AttributeFlag.GOD.ordinal()),
          new Switch("hidden", 1, CommandAccess.WIZARD, AttributeFlag.MDARK.ordinal()),
          Switch.of("html", 2, AttributeFlag.HTML.ordinal()),
          new Switch("ignore", 2, CommandAccess.WIZARD, AttributeFlag.NOCMD.ordinal()),
          new Switch("internal", 2, CommandAccess.WIZARD, AttributeFlag.INTERNAL.ordinal()),
          Switch.of("is_lock", 4, AttributeFlag.IS_LOCK.ordinal()),
          Switch.of("locked", 1, AttributeFlag.LOCK.ordinal()),
          Switch.of("no_clone", 5, AttributeFlag.NOCLONE.ordinal()),
          Switch.of("no_command", 5, AttributeFlag.NOPROG.ordinal()),
          Switch.of("no_inherit", 4, AttributeFlag.PRIVATE.ordinal()),
          Switch.of("no_parse", 4, AttributeFlag.NOPARSE.ordinal()),
          Switch.of("private", 1, AttributeFlag.ODARK.ordinal()),
          Switch.of("regexp", 1, AttributeFlag.REGEXP.ordinal()),
          Switch.of("visual", 1, AttributeFlag.VISUAL.ordinal()),
          Switch.of("wizard", 1, AttributeFlag.WIZARD.ordinal()));

  private static final AttributeFlag[] FLAGS = AttributeFlag.values();

  private AttributeCommands() {
    // command provider, do not instantiate
  }

  /** {@code @attribute/<switch> <attribute>[=<value>]}; without a switch, nothing happens. */
  @MushCommand(
      name = "@attribute",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "access",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = ATTRIB_ACCESS),
        @CommandSwitch(
            name = "delete",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = ATTRIB_DELETE),
        @CommandSwitch(
            name = "info",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = ATTRIB_INFO),
        @CommandSwitch(
            name = "rename",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = ATTRIB_RENAME)
      })
  private static void attribute(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String value) {
    AttributeTable table = db.attributes();
    String typed = name == null ? "" : name;
    if (db.config().patchEnabled(ProductionPatch.ATTRIB_WILDCARDS)
        && AttributeTable.isWildcardPattern(typed)) {
      wildcard(ctx, player, db, table, key & ~Switch.GOT_UNIQUE, typed, value == null ? "" : value);
      return;
    }
    AttributeDefinition definition = table.userDefined(typed);
    if (definition == null) {
      Notify.notify(ctx, player, "No such user-named attribute.");
      return;
    }
    String text = value == null ? "" : value;
    switch (key & ~Switch.GOT_UNIQUE) {
      case ATTRIB_ACCESS, ATTRIB_SETACCESS -> access(ctx, player, db, table, definition, text);
      case ATTRIB_RENAME -> {
        if (table.byName(text).isPresent()) {
          Notify.notify(ctx, player, "An attribute with that name already exists.");
        } else if (!table.rename(definition.name(), text)) {
          Notify.notify(ctx, player, "Attribute rename failed.");
        } else {
          Notify.notify(ctx, player, "Attribute renamed.");
        }
      }
      case ATTRIB_DELETE -> {
        table.delete(definition.name());
        Notify.notify(ctx, player, "Attribute deleted.");
      }
      case ATTRIB_INFO -> {
        if (definition.hasFlag(AttributeFlag.DELETED)) {
          Notify.notify(ctx, player, "That attribute has been deleted.");
        } else {
          Notify.notify(ctx, player, info(db, player, definition));
        }
      }
      default -> {
        // no switch: C's switch has no case for it
      }
    }
  }

  /**
   * {@code /access}: space-separated {@code attraccess_nametab} names (uppercased first), each
   * setting or ({@code !}) clearing its flag; unknown ones (and ones the player may not use) told.
   */
  private static void access(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      AttributeTable table,
      AttributeDefinition definition,
      String value) {
    Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
    flags.addAll(definition.flags());
    boolean success = changeFlags(ctx, player, db, flags, value);
    table.setFlags(definition, flags);
    if (success && !player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, "Attribute access changed.");
    }
  }

  /**
   * {@code ATTRIB_WILDCARDS}' wildcard attributes (never saved): {@code /access} makes or changes
   * one -- new attributes matching it get its flags -- and {@code /setaccess} also gives them to
   * the user-defined attributes already matching; {@code /info} shows one as {@code PATTERN
   * (WILDCARD): flags} (production-verified format). Guesses: a new wildcard starts with no flags,
   * {@code /setaccess} replaces the matching attributes' flags with the wildcard's, and {@code
   * /rename} and {@code /delete} don't work on wildcards (no such user-named attribute).
   */
  private static void wildcard(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      AttributeTable table,
      int key,
      String pattern,
      String value) {
    AttributeTable.Wildcard wildcard = table.wildcard(pattern);
    switch (key) {
      case ATTRIB_ACCESS, ATTRIB_SETACCESS -> {
        Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
        if (wildcard != null) {
          flags.addAll(wildcard.flags());
        }
        boolean success = changeFlags(ctx, player, db, flags, value);
        wildcard = table.setWildcard(pattern, flags);
        if (key == ATTRIB_SETACCESS) {
          for (AttributeDefinition definition : table.userDefinitions()) {
            if (WildcardMatcher.matches(wildcard.pattern(), definition.name())) {
              table.setFlags(definition, flags);
            }
          }
        }
        if (success && !player.hasFlag(Flag.QUIET)) {
          Notify.notify(ctx, player, "Attribute access changed.");
        }
      }
      case ATTRIB_INFO -> {
        if (wildcard == null) {
          Notify.notify(ctx, player, "No such user-named attribute.");
        } else {
          Notify.notify(
              ctx, player, info(db, player, wildcard.pattern() + " (WILDCARD)", wildcard.flags()));
        }
      }
      case ATTRIB_RENAME, ATTRIB_DELETE ->
          Notify.notify(ctx, player, "No such user-named attribute.");
      default -> {
        // no switch: nothing, as for a name
      }
    }
  }

  /**
   * The {@code /access} value's words applied to {@code flags}: each {@code attraccess_nametab}
   * name (uppercased first) sets or ({@code !}) clears its flag; unknown ones (and ones the player
   * may not use) are told. Returns whether any word was known.
   */
  private static boolean changeFlags(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      Set<AttributeFlag> flags,
      String value) {
    boolean success = false;
    for (String word : CLocale.toUpper(value).split(" ")) {
      if (word.isEmpty()) {
        continue;
      }
      boolean negate = word.charAt(0) == '!';
      String flagName = negate ? word.substring(1) : word;
      Switch entry = CommandAccess.searchNametab(db, player, DEFINITION_FLAG_NAMES, flagName);
      if (entry != null) {
        success = true;
        AttributeFlag flag = FLAGS[entry.key()];
        if (negate) {
          flags.remove(flag);
        } else {
          flags.add(flag);
        }
      } else {
        Notify.notify(ctx, player, "Unknown permission: " + flagName + ".");
      }
    }
    return success;
  }

  /**
   * {@code /info}: {@code NAME(number):} and the definition's flags ({@code listset_nametab}, those
   * the player may see). The number is jmush's persistence id, which counts from 256 like C's but
   * isn't C's in an imported database's later attributes.
   */
  private static String info(Database db, MushObject player, AttributeDefinition definition) {
    return info(db, player, definition.name() + "(" + definition.id() + ")", definition.flags());
  }

  /** {@code /info}'s line: {@code head:} and the flags the player may see. */
  private static String info(
      Database db, MushObject player, String head, Set<AttributeFlag> flags) {
    StringBuilder out = new StringBuilder(head).append(':');
    boolean god = AttributeAccess.isGod(player);
    for (Switch entry : DEFINITION_FLAG_NAMES) {
      if (flags.contains(FLAGS[entry.key()])
          && (god || CommandAccess.check(db, player, entry.perms()))) {
        out.append(' ').append(entry.name());
      }
    }
    return out.toString();
  }
}
