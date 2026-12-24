package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * A database's attribute definitions: the {@link BuiltinAttributes} plus user-defined names --
 * {@code db.c}'s {@code attr_name_htab} and {@code vattr.c}'s table together.
 *
 * <p>Lookup ({@link #byName}) uppercases the name (ASCII) and truncates it to 31 characters ({@code
 * VNAME_SIZE - 1}), as {@code atr_str} does, and checks built-ins before user-defined names. {@link
 * #getOrCreate} is {@code mkattr}: a name that doesn't resolve becomes a new user-defined attribute
 * -- stored uppercased, flagged {@link AttributeFlag#ODARK} ({@code mudconf.vattr_flags}' default)
 * -- provided it's a valid name ({@code ok_attr_name}).
 *
 * <p>User-defined ids start at 256 ({@code A_USER_START}) and simply count up. Unlike C, they don't
 * skip multiples of 128 and are never renumbered: they're only persistence keys (see {@link
 * AttributeDefinition}), and softcode can't observe them.
 */
public final class AttributeTable {

  /** {@code VNAME_SIZE - 1}: the longest attribute name C keeps. */
  public static final int MAX_NAME_LENGTH = 31;

  /** {@code A_USER_START}: the first user-defined attribute id. */
  public static final int FIRST_USER_ID = 256;

  /** {@code ok_attr_name}'s punctuation allowed after the first letter. */
  private static final String NAME_PUNCTUATION = "'?!`/-_.@#$^&~=+<>()%";

  private static final Map<String, AttributeDefinition> BUILTIN_BY_NAME = new HashMap<>();

  static {
    for (AttributeDefinition definition : BuiltinAttributes.ALL) {
      BUILTIN_BY_NAME.put(normalize(definition.name()), definition);
    }
  }

  private final Map<String, AttributeDefinition> userByName = new HashMap<>();

  /** The {@link PatchAttributes} switched on: built-ins of this table only. */
  private final Map<String, AttributeDefinition> patchByName = new HashMap<>();

  /**
   * {@code ATTRIB_WILDCARDS}' wildcard attributes, in the order they were made: never saved, as in
   * production, where #1 sets them up again after every restart.
   */
  private final List<Wildcard> wildcards = new ArrayList<>();

  private final Map<String, AttributeDefinition> aliases = new HashMap<>();
  private final Map<Integer, AttributeDefinition> byId = new HashMap<>();
  private int nextId = FIRST_USER_ID;

  /** {@code mudconf.vattr_flags}: what {@link #getOrCreate} gives a new attribute. */
  private Set<AttributeFlag> newFlags = Set.of(AttributeFlag.ODARK);

  /** {@code user_attr_access}: the flags new user-defined attributes get. */
  public Set<AttributeFlag> newFlags() {
    return newFlags;
  }

  public void setNewFlags(Set<AttributeFlag> flags) {
    newFlags = Set.copyOf(flags);
  }

  /**
   * {@code attr_access}: replaces a built-in attribute's definition flags. The built-in definitions
   * are one table for the whole process, as C's {@code attr[]}, so every database in it sees this.
   */
  public void setBuiltinFlags(AttributeDefinition builtin, Set<AttributeFlag> flags) {
    builtin.setFlags(flags);
    namesChanged();
  }

  /**
   * The user-defined attributes made, changed or deleted since the last dump, by id; ids aren't
   * used again, so what isn't {@link #byId} any more was deleted.
   */
  private final Set<Integer> changed = new TreeSet<>();

  /**
   * The ids of the user-defined attributes changed since the last dump, deleted ones too; a copy.
   */
  public Set<Integer> changedDefinitions() {
    return new TreeSet<>(changed);
  }

  /** Marks the user-defined attributes with these ids as changed since the last dump. */
  public void markChanged(Set<Integer> ids) {
    changed.addAll(ids);
  }

  /** Forgets the changes in {@code saved}, which a dump has taken. */
  public void clearChanged(Set<Integer> saved) {
    changed.removeAll(saved);
  }

  /** Counts the changes {@link #version()} tells of. */
  private int version;

  /**
   * Changes whenever something about the definitions there are does: one deleted, renamed or hidden
   * by an alias or a built-in, or its flags -- for caches of what objects' attributes are. A new
   * definition doesn't change it: its name meant nothing before, and no object can have a value
   * under it yet.
   */
  public int version() {
    return version;
  }

  /** How many names {@link #found} holds. */
  static final int MAX_FOUND = 8192;

  /**
   * What {@link #lookup} found, by the name as it was asked for, which saves uppercasing it and
   * searching the tables again. Only names that were found (one that wasn't may be defined at any
   * time) and that aren't cut. Emptied when it's full or {@link #version()} changes. A plain map:
   * the game thread is its only user, and a Guava cache's bookkeeping on every read costs most of
   * what this saves.
   */
  private final Map<String, AttributeDefinition> found = new HashMap<>();

  /** Existing definitions changed: see {@link #version()}. */
  private void namesChanged() {
    version++;
    found.clear();
  }

  /** How many names {@link #found} holds, for tests. */
  int foundNames() {
    return found.size();
  }

  public AttributeTable() {
    for (AttributeDefinition definition : BuiltinAttributes.ALL) {
      byId.put(definition.id(), definition);
    }
    for (AttributeDefinition definition : PatchAttributes.ALL) {
      byId.put(definition.id(), definition);
    }
  }

  /**
   * Makes one of the {@link PatchAttributes} a built-in of this table (its patch is on): found by
   * name before aliases and user-defined names.
   */
  public void enablePatchAttribute(AttributeDefinition definition) {
    if (!PatchAttributes.isPatchAttribute(definition)) {
      throw new IllegalArgumentException("not a patch attribute: " + definition);
    }
    String key = normalize(definition.name());
    patchByName.put(key, definition);
    hideUserDefined(key);
    namesChanged();
  }

  /** Whether {@code definition}, one of the {@link PatchAttributes}, is switched on here. */
  public boolean isEnabled(AttributeDefinition definition) {
    return patchByName.get(normalize(definition.name())) == definition;
  }

  /** {@code atr_str}: the definition for {@code name}, built-in or user-defined. */
  public Optional<AttributeDefinition> byName(String name) {
    return Optional.ofNullable(lookup(name));
  }

  /**
   * Whether {@code definition} (one of this table's) is still what its name means: false once it's
   * deleted, whose values objects may still hold, or while a built-in or an alias has its name.
   * Listing an object's attributes asks this for each one, so user-defined ones, nearly all of
   * them, are marked instead of looked up.
   */
  public boolean isCurrent(AttributeDefinition definition) {
    return definition.id() >= FIRST_USER_ID
        ? definition.isReachable()
        : lookup(definition.name()) == definition;
  }

  /** {@code key} now names a built-in or an alias, found before a user-defined attribute. */
  private void hideUserDefined(String key) {
    AttributeDefinition hidden = userByName.get(key);
    if (hidden != null) {
      hidden.setReachable(false);
    }
  }

  /**
   * {@link #byName} without the {@code Optional}: the definition, or {@code null}. For the lookups
   * every {@code u()}/{@code get()}/{@code v()} makes.
   */
  public AttributeDefinition lookup(String name) {
    AttributeDefinition known = found.get(name);
    return known != null ? known : search(name);
  }

  /** {@link #lookup} in the tables. */
  private AttributeDefinition search(String name) {
    String key = normalize(name);
    AttributeDefinition definition = builtin(key);
    if (definition == null) {
      definition = aliases.get(key);
    }
    if (definition == null) {
      definition = userByName.get(key);
    }
    if (definition != null && name.length() <= MAX_NAME_LENGTH) {
      if (found.size() >= MAX_FOUND) {
        found.clear();
      }
      found.put(name, definition);
    }
    return definition;
  }

  /** A built-in by normalized name: C's own, or a switched-on patch's. */
  private AttributeDefinition builtin(String key) {
    AttributeDefinition definition = BUILTIN_BY_NAME.get(key);
    return definition != null || patchByName.isEmpty() ? definition : patchByName.get(key);
  }

  /**
   * {@code attr_alias}: makes {@code alias} another name for a built-in attribute (C adds it to the
   * built-in name table, so it's found before user-defined names). Refused, as by C's {@code
   * hashadd}, if {@code target} isn't a built-in (or an earlier alias) or {@code alias} is taken.
   *
   * @return whether the alias was added
   */
  public boolean addAlias(String alias, String target) {
    String aliasKey = normalize(alias);
    String targetKey = normalize(target);
    AttributeDefinition definition = builtin(targetKey);
    if (definition == null) {
      definition = aliases.get(targetKey);
    }
    if (definition == null || builtin(aliasKey) != null || aliases.containsKey(aliasKey)) {
      return false;
    }
    aliases.put(aliasKey, definition);
    hideUserDefined(aliasKey);
    namesChanged();
    return true;
  }

  /**
   * A built-in attribute or an {@code attr_alias} by name (C's {@code attr_name_htab}, which
   * user-defined names aren't in); {@code null} if neither.
   */
  public AttributeDefinition builtinOrAlias(String name) {
    String key = normalize(name);
    AttributeDefinition definition = builtin(key);
    return definition != null ? definition : aliases.get(key);
  }

  /** {@code mudstate.attr_next}: the id the next new user attribute gets. */
  public int nextId() {
    return nextId;
  }

  /** The user-defined attributes, by id; for persistence. */
  public List<AttributeDefinition> userDefinitions() {
    List<AttributeDefinition> all = new ArrayList<>(userByName.values());
    all.sort(Comparator.comparingInt(AttributeDefinition::id));
    return all;
  }

  /** Whether {@code definition} is still this table's (not deleted); for persistence. */
  public boolean isDefined(AttributeDefinition definition) {
    return byId.get(definition.id()) == definition;
  }

  /** For persistence and import only. */
  public Optional<AttributeDefinition> byId(int id) {
    return Optional.ofNullable(byId.get(id));
  }

  /**
   * {@code mkattr}: the existing definition for {@code name}, or a newly created user-defined one;
   * empty if {@code name} doesn't resolve and isn't a valid new attribute name.
   */
  public Optional<AttributeDefinition> getOrCreate(String name) {
    Optional<AttributeDefinition> existing = byName(name);
    if (existing.isPresent()) {
      return existing;
    }
    Wildcard wildcard = wildcards.isEmpty() ? null : matchingWildcard(normalize(name));
    return define(name, nextId, wildcard != null ? wildcard.flags : newFlags);
  }

  /**
   * {@code vattr_define}: defines a user attribute with a given id and flags (for import), or
   * returns the existing user definition of that name. Empty if the name is invalid, if it's
   * already a built-in attribute's name or an alias (the user attribute could never be found by
   * it), if {@code id} is below {@link #FIRST_USER_ID} (a built-in's number) or if another
   * attribute already has {@code id}. C trusts its own database there; jmush checks, since an
   * import could otherwise shadow or replace a definition.
   */
  public Optional<AttributeDefinition> define(String name, int id, Set<AttributeFlag> flags) {
    String key = normalize(name);
    if (!isValidName(key)) {
      return Optional.empty();
    }
    AttributeDefinition existing = userByName.get(key);
    if (existing != null) {
      return Optional.of(existing);
    }
    if (id < FIRST_USER_ID
        || byId.containsKey(id)
        || builtin(key) != null
        || aliases.containsKey(key)) {
      return Optional.empty();
    }
    AttributeDefinition definition = new AttributeDefinition(id, key, flags);
    userByName.put(key, definition);
    byId.put(id, definition);
    changed.add(id);
    nextId = Math.max(nextId, id + 1);
    return Optional.of(definition);
  }

  /**
   * {@code vattr_find}: a user-defined attribute by name (uppercased, cut to {@link
   * #MAX_NAME_LENGTH}) -- never a built-in or an alias; {@code null} if none.
   */
  public AttributeDefinition userDefined(String name) {
    return userByName.get(normalize(name));
  }

  /**
   * {@code @attribute/access}: replaces a user-defined attribute's definition flags (every value
   * stored under it sees them, as C's value points at the same {@code VATTR}).
   *
   * @throws IllegalArgumentException if {@code definition} isn't one of this table's user ones
   */
  public void setFlags(AttributeDefinition definition, Set<AttributeFlag> flags) {
    if (userByName.get(definition.name()) != definition) {
      throw new IllegalArgumentException("not a user-defined attribute: " + definition);
    }
    definition.setFlags(flags);
    changed.add(definition.id());
    namesChanged();
  }

  /**
   * Removes a user-defined attribute's name. Values still stored under it become unreachable by
   * name, and re-creating the name makes a new definition they don't belong to -- as in C.
   *
   * @return whether {@code name} named a user-defined attribute
   */
  public boolean delete(String name) {
    AttributeDefinition removed = userByName.remove(normalize(name));
    if (removed == null) {
      return false;
    }
    removed.setReachable(false);
    byId.remove(removed.id());
    changed.add(removed.id());
    namesChanged();
    return true;
  }

  /**
   * Renames a user-defined attribute; every value stored under it follows, since values point at
   * the definition.
   *
   * @return whether the rename happened: {@code oldName} must be user-defined, and {@code newName}
   *     valid and not already taken
   */
  public boolean rename(String oldName, String newName) {
    String oldKey = normalize(oldName);
    String newKey = normalize(newName);
    AttributeDefinition definition = userByName.get(oldKey);
    if (definition == null || !isValidName(newKey) || byName(newKey).isPresent()) {
      return false;
    }
    userByName.remove(oldKey);
    definition.rename(newKey);
    definition.setReachable(true); // nothing else has the new name
    changed.add(definition.id());
    userByName.put(newKey, definition);
    namesChanged();
    return true;
  }

  // --- ATTRIB_WILDCARDS ---

  /**
   * A wildcard attribute ({@code ATTRIB_WILDCARDS}): new attributes whose name matches {@code
   * pattern} get {@code flags} instead of {@link #newFlags}.
   */
  public static final class Wildcard {
    private final String pattern;
    private Set<AttributeFlag> flags;

    private Wildcard(String pattern, Set<AttributeFlag> flags) {
      this.pattern = pattern;
      this.flags = Set.copyOf(flags);
    }

    /** The pattern, uppercased and cut like a name. */
    public String pattern() {
      return pattern;
    }

    public Set<AttributeFlag> flags() {
      return flags;
    }
  }

  /**
   * Whether {@code name} is a wildcard pattern ({@code *} or {@code ?}, which names can't hold).
   */
  public static boolean isWildcardPattern(String name) {
    return name.indexOf('*') >= 0 || name.indexOf('?') >= 0;
  }

  /** The wildcard attribute with exactly this pattern (uppercased and cut first), or null. */
  public Wildcard wildcard(String pattern) {
    String key = normalize(pattern);
    for (Wildcard wildcard : wildcards) {
      if (wildcard.pattern.equals(key)) {
        return wildcard;
      }
    }
    return null;
  }

  /** Makes or changes the wildcard attribute {@code pattern}. */
  public Wildcard setWildcard(String pattern, Set<AttributeFlag> flags) {
    Wildcard wildcard = wildcard(pattern);
    if (wildcard == null) {
      wildcard = new Wildcard(normalize(pattern), flags);
      wildcards.add(wildcard);
    } else {
      wildcard.flags = Set.copyOf(flags);
    }
    return wildcard;
  }

  /**
   * The first wildcard attribute (in the order they were made -- a guess) whose pattern matches the
   * normalized {@code name}, or null.
   */
  private Wildcard matchingWildcard(String name) {
    for (Wildcard wildcard : wildcards) {
      if (WildcardMatcher.matches(wildcard.pattern, name)) {
        return wildcard;
      }
    }
    return null;
  }

  /** Uppercases (ASCII) and truncates to {@link #MAX_NAME_LENGTH}, as {@code atr_str} does. */
  static String normalize(String name) {
    String truncated = name.length() > MAX_NAME_LENGTH ? name.substring(0, MAX_NAME_LENGTH) : name;
    return CLocale.toUpper(truncated); // ASCII-only, as C's: Java's maps ß to SS
  }

  /**
   * {@code ok_attr_name}: an ASCII letter first, then ASCII letters, digits and the punctuation in
   * {@link #NAME_PUNCTUATION}.
   */
  static boolean isValidName(String name) {
    if (name.isEmpty() || !CLocale.isAlpha(name.charAt(0))) {
      return false;
    }
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if (!CLocale.isAlpha(c) && !CLocale.isDigit(c) && NAME_PUNCTUATION.indexOf(c) < 0) {
        return false;
      }
    }
    return true;
  }
}
