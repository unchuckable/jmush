package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * {@code atr_match}: an object's pattern attributes -- {@code ^pattern:commands} listens and {@code
 * $pattern:commands} commands -- matched against a string; each match queues its commands for the
 * object, caused by the player, with what the wildcards (or, with the {@code REGEXP} attribute
 * flag, the regular expression's groups) matched as {@code %0}-{@code %9}.
 *
 * <p>Every typed line that isn't a built-in searches many objects, so each object keeps an index of
 * its own pattern attributes ({@link MushObject#patternCache}): in attribute order, with the
 * pattern's literal start and any regular expression prepared. It's built on the first search and
 * dropped when the object's attributes change, or when attribute names resolve differently ({@code
 * AttributeTable.version}). Everything C observably does per search still happens per search, in
 * C's order: the USE lock (which may run softcode), HALTED and COMMANDS, the parent walk with a
 * child's attributes hiding its parents'. Nothing is allocated until a pattern matches.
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
   * {@code NOPARSE} attribute. Nothing on a HALTED object, nor {@code $}-patterns on one without
   * COMMANDS ({@code require_cmds_flag}); a failed USE lock stops the search.
   */
  public static boolean match(
      ExecutionContext ctx,
      MushObject thing,
      MushObject player,
      char type,
      String str,
      String rawStr,
      boolean checkParents) {
    Database db = ctx.database();
    if (thing.hasFlag(Flag.HALTED)
        || (type == COMMAND && !thing.hasFlag(Flag.COMMANDS) && db.config().requireCmdsFlag())) {
      return false;
    }
    MushObject parent = db.get(thing.getParent());
    if (!checkParents || !MushObject.isGood(parent)) {
      return matchLevel(ctx, thing, thing, player, type, str, rawStr, null, 0) > 0;
    }
    int limit = db.config().parentRecursionLimit();
    MushObject[] levels = new MushObject[Math.max(limit, 1)];
    boolean matched = false;
    MushObject level = thing;
    for (int depth = 0; MushObject.isGood(level) && depth < limit; depth++) {
      levels[depth] = level;
      int result = matchLevel(ctx, thing, level, player, type, str, rawStr, levels, depth);
      if (result > 0) {
        matched = true;
      } else if (result < 0) {
        return matched;
      }
      level = db.get(level.getParent());
    }
    return matched;
  }

  /**
   * {@code atr_match1}: {@code level}'s own patterns, run for {@code thing}; 1 on a match, 0 on
   * none, -1 if {@code player} fails {@code level}'s USE lock. Above the first level ({@code depth
   * > 0}) PRIVATE attributes and those the levels below ({@code levels[0..depth-1]}) have are
   * skipped.
   */
  private static int matchLevel(
      ExecutionContext ctx,
      MushObject thing,
      MushObject level,
      MushObject player,
      char type,
      String str,
      String rawStr,
      MushObject[] levels,
      int depth) {
    if (!Locks.couldDoit(ctx, player, level, BuiltinAttributes.LUSE)) {
      return -1;
    }
    int match = 0;
    for (Pattern pattern : index(ctx.database(), level).patterns) {
      if (pattern.type != type) {
        continue;
      }
      if (depth > 0
          && (pattern.instancePrivate
              || pattern.attribute.hasFlag(AttributeFlag.PRIVATE)
              || hiddenBelow(pattern.attribute, levels, depth))) {
        continue;
      }
      String subject = pattern.noparse ? rawStr : str;
      String[] args = pattern.match(subject);
      if (args != null) {
        match = 1;
        Queue.waitQue(
            ctx,
            thing,
            player,
            0,
            null,
            null,
            pattern.command,
            Arrays.asList(args),
            ctx.command().registerTexts());
      }
    }
    return match;
  }

  /**
   * Whether a lower level has {@code attribute} as C's {@code parent_htab} would remember it: the
   * first level any it has, higher ones unless it's PRIVATE there.
   */
  private static boolean hiddenBelow(
      AttributeDefinition attribute, MushObject[] levels, int depth) {
    if (levels[0].getAttribute(attribute) != null) {
      return true;
    }
    for (int i = 1; i < depth; i++) {
      AttributeValue value = levels[i].getAttribute(attribute);
      if (value != null && !value.hasFlag(AttributeFlag.PRIVATE)) {
        return true;
      }
    }
    return false;
  }

  /**
   * One pattern matched as {@code atr_match1} matches it, outside an object's index (for the
   * attributes of an {@code @addcommand}): {@code wild()} (case-insensitive wildcards) or, with
   * {@code regexp}, {@code regexp_match} (a broken expression matches nothing). {@code %0}-{@code
   * %9} on a match, else {@code null}.
   */
  public static String[] matchArgs(String pattern, boolean regexp, String subject) {
    if (regexp) {
      Regexp compiled;
      try {
        compiled = Regexp.compile(pattern);
      } catch (Regexp.RegexpException e) {
        return null;
      }
      Regexp.Match match = compiled.exec(subject);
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
    if (!WildcardMatcher.matches(pattern, subject)) {
      return null;
    }
    return WildcardMatcher.capture(pattern, subject, ARGS);
  }

  /** {@code object}'s pattern index, built if it has none or attribute names changed since. */
  private static Index index(Database db, MushObject object) {
    int version = db.attributes().version();
    if (object.patternCache() instanceof Index index && index.version == version) {
      return index;
    }
    List<Pattern> patterns = null;
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : object.getAttributes().entrySet()) {
      Pattern pattern = Pattern.of(db, entry.getKey(), entry.getValue());
      if (pattern != null) {
        if (patterns == null) {
          patterns = new ArrayList<>();
        }
        patterns.add(pattern);
      }
    }
    Index index =
        new Index(version, patterns == null ? NO_PATTERNS : patterns.toArray(new Pattern[0]));
    object.setPatternCache(index);
    return index;
  }

  private static final Pattern[] NO_PATTERNS = new Pattern[0];

  /** One object's pattern attributes, valid while attribute names resolve as at {@code version}. */
  private record Index(int version, Pattern[] patterns) {}

  /** One {@code $}/{@code ^} attribute, ready to match. */
  private static final class Pattern {
    final AttributeDefinition attribute;
    final char type;
    final String pattern;
    final String command;
    final boolean instancePrivate;
    final boolean noparse;

    /** The compiled regular expression ({@code REGEXP}); {@code null} for a wildcard pattern. */
    final Regexp regexp;

    /** Whether a {@code REGEXP} pattern failed to compile: it never matches. */
    final boolean broken;

    /** A wildcard pattern's literal start, lowercased (ASCII): a subject must begin with it. */
    final String prefix;

    private Pattern(
        AttributeDefinition attribute,
        char type,
        String pattern,
        String command,
        AttributeValue value) {
      this.attribute = attribute;
      this.type = type;
      this.pattern = pattern;
      this.command = command;
      this.instancePrivate = value.hasFlag(AttributeFlag.PRIVATE);
      this.noparse = value.hasFlag(AttributeFlag.NOPARSE);
      Regexp compiled = null;
      boolean failed = false;
      if (value.hasFlag(AttributeFlag.REGEXP)) {
        try {
          compiled = Regexp.compile(pattern);
        } catch (Regexp.RegexpException e) {
          failed = true; // regexp_match: a pattern error is just no match
        }
      }
      this.regexp = compiled;
      this.broken = failed;
      this.prefix = value.hasFlag(AttributeFlag.REGEXP) ? "" : literalPrefix(pattern);
    }

    /**
     * {@code atr_match1}'s checks before matching: a resolvable definition without NOPROG, text
     * starting with {@code $} or {@code ^}, no NOPROG on the value, and a first unescaped {@code
     * :}; {@code null} for anything else.
     */
    static Pattern of(Database db, AttributeDefinition attribute, AttributeValue value) {
      String text = value.text();
      if (text.isEmpty() || (text.charAt(0) != COMMAND && text.charAt(0) != LISTEN)) {
        return null;
      }
      if (db.attributes().lookup(attribute.name()) != attribute
          || attribute.hasFlag(AttributeFlag.NOPROG)
          || value.hasFlag(AttributeFlag.NOPROG)) {
        return null;
      }
      int colon = 1;
      while (colon < text.length()
          && (text.charAt(colon) != ':' || text.charAt(colon - 1) == '\\')) {
        colon++;
      }
      if (colon >= text.length()) {
        return null;
      }
      return new Pattern(
          attribute, text.charAt(0), text.substring(1, colon), text.substring(colon + 1), value);
    }

    /** {@code %0}-{@code %9} if {@code subject} matches, else {@code null}. */
    String[] match(String subject) {
      if (regexp != null) {
        return regexpMatch(subject);
      }
      if (broken || !startsWith(subject) || !WildcardMatcher.matches(pattern, subject)) {
        return null;
      }
      return WildcardMatcher.capture(pattern, subject, ARGS);
    }

    private boolean startsWith(String subject) {
      if (subject.length() < prefix.length()) {
        return false;
      }
      for (int i = 0; i < prefix.length(); i++) {
        char c = subject.charAt(i);
        if (c >= 'A' && c <= 'Z') {
          c += 'a' - 'A';
        }
        if (c != prefix.charAt(i)) {
          return false;
        }
      }
      return true;
    }

    /**
     * {@code regexp_match}: the whole match and the groups as {@code %0}-{@code %9}, up to the
     * first group that didn't take part.
     */
    private String[] regexpMatch(String subject) {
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

    /** The characters before the first unescaped wildcard, escapes resolved, ASCII-lowercased. */
    private static String literalPrefix(String pattern) {
      StringBuilder prefix = new StringBuilder();
      for (int i = 0; i < pattern.length(); i++) {
        char c = pattern.charAt(i);
        if (c == '*' || c == '?') {
          break;
        }
        if (c == '\\') {
          if (++i >= pattern.length()) {
            break;
          }
          c = pattern.charAt(i);
        }
        prefix.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
      }
      return prefix.toString();
    }
  }
}
