package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code atr_match}: an object's pattern attributes -- {@code ^pattern:commands} listens and {@code
 * $pattern:commands} commands -- matched against a string; each match queues its commands for the
 * object, caused by the player, with what the wildcards (or, with the {@code REGEXP} attribute
 * flag, the regular expression's groups) matched as {@code %0}-{@code %9}.
 */
public final class CommandPatterns {

  /** {@code AMATCH_LISTEN}: {@code ^}-patterns. */
  public static final char LISTEN = '^';

  /** {@code AMATCH_CMD}: {@code $}-patterns. */
  public static final char COMMAND = '$';

  private static final int ARGS = 10;

  private CommandPatterns() {
    // static helpers, do not instantiate
  }

  /**
   * {@code atr_match(thing, player, type, str, raw_str, check_parents)}: whether any of {@code
   * thing}'s {@code type} patterns (with {@code checkParents}, its parents' too, a child's
   * attribute hiding the parents' of the same name) matched {@code str} -- {@code rawStr} for a
   * {@code NOPARSE} attribute. Nothing on a HALTED object; a failed USE lock stops the search.
   */
  public static boolean match(
      ExecutionContext ctx,
      MushObject thing,
      MushObject player,
      char type,
      String str,
      String rawStr,
      boolean checkParents) {
    if (thing.hasFlag(Flag.HALTED)) {
      return false;
    }
    if (!checkParents) {
      return matchOne(ctx, thing, thing, player, type, str, rawStr, null, false) > 0;
    }
    Database db = ctx.database();
    boolean matched = false;
    Set<AttributeDefinition> seen = new HashSet<>();
    boolean exclude = false;
    MushObject parent = thing;
    for (int level = 0;
        MushObject.isGood(parent) && level < db.config().parentRecursionLimit();
        level++) {
      MushObject next = db.get(parent.getParent());
      int result =
          matchOne(
              ctx,
              thing,
              parent,
              player,
              type,
              str,
              rawStr,
              MushObject.isGood(next) ? seen : null,
              exclude);
      if (result > 0) {
        matched = true;
      } else if (result < 0) {
        return matched;
      }
      exclude = true;
      parent = next;
    }
    return matched;
  }

  /**
   * {@code atr_match1}: {@code parent}'s patterns, run for {@code thing}; 1 on a match, 0 on none,
   * -1 if {@code player} fails {@code parent}'s USE lock. With {@code exclude}, attributes already
   * seen lower down and {@code PRIVATE} ones are skipped; {@code seen} (if not null) collects the
   * names looked at here.
   */
  private static int matchOne(
      ExecutionContext ctx,
      MushObject thing,
      MushObject parent,
      MushObject player,
      char type,
      String str,
      String rawStr,
      Set<AttributeDefinition> seen,
      boolean exclude) {
    if (!Locks.couldDoit(ctx, player, parent, BuiltinAttributes.LUSE)) {
      return -1;
    }
    Database db = ctx.database();
    int match = 0;
    // a copy: a queued match can't change the list, but a lock evaluation could
    List<Map.Entry<AttributeDefinition, AttributeValue>> attributes =
        new ArrayList<>(parent.getAttributes().entrySet());
    for (Map.Entry<AttributeDefinition, AttributeValue> attribute : attributes) {
      AttributeDefinition definition = attribute.getKey();
      if (db.attributes().lookup(definition.name()) != definition
          || definition.flags().contains(AttributeFlag.NOPROG)) {
        continue;
      }
      if (exclude
          && (definition.flags().contains(AttributeFlag.PRIVATE)
              || (seen != null && seen.contains(definition)))) {
        continue;
      }
      AttributeValue value = attribute.getValue();
      if (exclude && value.flags().contains(AttributeFlag.PRIVATE)) {
        continue;
      }
      if (seen != null) {
        seen.add(definition);
      }
      String text = value.text();
      if (text.isEmpty()
          || text.charAt(0) != type
          || value.flags().contains(AttributeFlag.NOPROG)) {
        continue;
      }
      int colon = 1;
      while (colon < text.length()
          && (text.charAt(colon) != ':' || text.charAt(colon - 1) == '\\')) {
        colon++;
      }
      if (colon >= text.length()) {
        continue;
      }
      String pattern = text.substring(1, colon);
      String subject = value.flags().contains(AttributeFlag.NOPARSE) ? rawStr : str;
      String[] args =
          value.flags().contains(AttributeFlag.REGEXP)
              ? regexpMatch(pattern, subject)
              : WildcardMatcher.capture(pattern, subject, ARGS);
      if (args != null) {
        match = 1;
        Queue.waitQue(
            ctx,
            thing,
            player,
            0,
            null,
            null,
            text.substring(colon + 1),
            Arrays.asList(args),
            ctx.command().registerTexts());
      }
    }
    return match;
  }

  /**
   * {@code regexp_match}: the whole match and the groups as {@code %0}-{@code %9}, up to the first
   * group that didn't take part; {@code null} if it doesn't match or doesn't compile.
   */
  private static String[] regexpMatch(String pattern, String subject) {
    Regexp regexp;
    try {
      regexp = Regexp.compile(pattern);
    } catch (Regexp.RegexpException e) {
      return null;
    }
    Regexp.Match match = regexp.exec(subject);
    if (match == null) {
      return null;
    }
    String[] args = new String[ARGS];
    for (int i = 0; i < ARGS; i++) {
      String group = match.group(i);
      if (group == null) {
        break;
      }
      args[i] = group;
    }
    return args;
  }
}
