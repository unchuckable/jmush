package com.github.unchuckable.jmush.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A mutable game object: dbref, name, type, owner, parent, flags, powers, and its attribute values.
 * Setters mutate this object and return {@code this} for chaining. Flag and power sets are owned by
 * the object: the getters return unmodifiable views, and the bulk setters copy their argument -- so
 * the only way to change them is through this class.
 *
 * <p>Attribute values are keyed by {@link AttributeDefinition} (by identity) and kept in the order
 * they were first set, as C's per-object attribute list ({@code al_add} appends): re-setting an
 * existing attribute keeps its place, clearing it removes it, and setting it again then appends it.
 * That's the order {@code lattr()}/{@code examine} show. Reading <em>with</em> inheritance and
 * permission checks is {@link AttributeAccess}'s job; this class only holds the object's own
 * values.
 */
public class MushObject {

  private DbRef dbRef = DbRef.NOTHING;
  private String name = "";

  private final EnumSet<Power> powers = EnumSet.noneOf(Power.class);
  private final EnumSet<Flag> flags = EnumSet.noneOf(Flag.class);

  private ObjectType type = ObjectType.THING;
  private DbRef owner = DbRef.NOTHING;
  private DbRef parent = DbRef.NOTHING;

  // C's location fields, with C's per-type meanings (db.h's struct object); Locations gives them
  // their typed names (home, dropto, exit source/destination) and does the list surgery.
  private DbRef location = DbRef.NOTHING;
  private DbRef contents = DbRef.NOTHING;
  private DbRef exits = DbRef.NOTHING;
  private DbRef next = DbRef.NOTHING;
  private DbRef link = DbRef.NOTHING;
  private DbRef zone = DbRef.NOTHING;
  private int pennies;

  private final Map<AttributeDefinition, AttributeValue> attributes = new LinkedHashMap<>();

  // stack and x-variables, created on first use: most objects never have any
  private TransientState transientState;

  // the database holding this object, told about changes to what its player index depends on
  private Database database;

  /**
   * C's {@code Good_obj} on an object already looked up: it exists and its type isn't garbage.
   * {@code null}-safe, since lookups return {@code null} for no object.
   */
  public static boolean isGood(MushObject x) {
    return x != null && x.getType().isGood();
  }

  /** Called by {@link Database#add}: this object now lives in {@code database} (or none). */
  void setDatabase(Database database) {
    this.database = database;
  }

  /** Marks this object for the next dump ({@link Database#markChanged}). */
  private void changed() {
    if (database != null) {
      database.markChanged(this);
    }
  }

  private void indexChanged() {
    if (database != null) {
      database.playerIndexChanged(this);
    }
  }

  public MushObject setDbRef(DbRef dbRef) {
    this.dbRef = dbRef;
    return this;
  }

  /** Defaults to {@link DbRef#NOTHING} until set. */
  public DbRef getDbRef() {
    return dbRef;
  }

  /** Sets the name, which must not be {@code null}. */
  public MushObject setName(String name) {
    changed();
    this.name = Objects.requireNonNull(name, "name");
    indexChanged();
    return this;
  }

  /** The name as stored ({@code ""} until set), for an exit with its {@code ;} aliases. */
  public String getName() {
    return this.name;
  }

  /** Replaces all flags with a copy of {@code flags}. */
  public MushObject setFlags(Set<Flag> flags) {
    changed();
    this.flags.clear();
    this.flags.addAll(flags);
    indexChanged(); // CONNECTED
    return this;
  }

  public MushObject addFlag(Flag flag) {
    changed();
    this.flags.add(flag);
    if (flag == Flag.CONNECTED) {
      indexChanged();
    }
    return this;
  }

  public MushObject removeFlag(Flag flag) {
    changed();
    this.flags.remove(flag);
    if (flag == Flag.CONNECTED) {
      indexChanged();
    }
    return this;
  }

  /** An unmodifiable view; it reflects later changes made through this object. */
  public Set<Flag> getFlags() {
    return Collections.unmodifiableSet(flags);
  }

  public boolean hasFlag(Flag flag) {
    return this.flags.contains(flag);
  }

  /** Replaces all powers with a copy of {@code powers}. */
  public MushObject setPowers(Set<Power> powers) {
    changed();
    this.powers.clear();
    this.powers.addAll(powers);
    return this;
  }

  public MushObject addPower(Power power) {
    changed();
    this.powers.add(power);
    return this;
  }

  /** Clears a power. */
  public MushObject removePower(Power power) {
    changed();
    powers.remove(power);
    return this;
  }

  /** An unmodifiable view; it reflects later changes made through this object. */
  public Set<Power> getPowers() {
    return Collections.unmodifiableSet(powers);
  }

  public boolean hasPower(Power power) {
    return this.powers.contains(power);
  }

  /** Defaults to {@link ObjectType#THING}. */
  public ObjectType getType() {
    return type;
  }

  public MushObject setType(ObjectType type) {
    changed();
    this.type = type;
    indexChanged();
    return this;
  }

  /** C's {@code Owner()}; a player owns itself. Defaults to {@link DbRef#NOTHING}. */
  public DbRef getOwner() {
    return owner;
  }

  public MushObject setOwner(DbRef owner) {
    changed();
    this.owner = owner;
    return this;
  }

  /** C's {@code Parent()}, for attribute inheritance. Defaults to {@link DbRef#NOTHING}. */
  public DbRef getParent() {
    return parent;
  }

  public MushObject setParent(DbRef parent) {
    changed();
    this.parent = parent;
    return this;
  }

  /**
   * C's {@code location} field: for a player or thing, where it is; for a room, its dropto; for an
   * exit, its destination. See {@link Locations} for the typed views.
   */
  public DbRef getLocation() {
    return location;
  }

  public MushObject setLocation(DbRef location) {
    changed();
    this.location = location;
    return this;
  }

  /** C's {@code contents}: the head of this room's, thing's or player's contents list. */
  public DbRef getContents() {
    return contents;
  }

  public MushObject setContents(DbRef contents) {
    changed();
    this.contents = contents;
    return this;
  }

  /**
   * C's {@code exits}: for a room, thing or player, the head of its exits list; for an exit, the
   * object it leads out of (its source).
   */
  public DbRef getExits() {
    return exits;
  }

  public MushObject setExits(DbRef exits) {
    changed();
    this.exits = exits;
    return this;
  }

  /** C's {@code next}: the following member of the contents or exits list this object is in. */
  public DbRef getNext() {
    return next;
  }

  public MushObject setNext(DbRef next) {
    changed();
    this.next = next;
    return this;
  }

  /** {@code Zone(x)}: the zone object ({@code @chzone}), {@code NOTHING} if none. */
  public DbRef getZone() {
    return zone;
  }

  public MushObject setZone(DbRef zone) {
    changed();
    this.zone = zone;
    return this;
  }

  /**
   * {@code Pennies(x)}: a player's money, a thing's value (C keeps it in the internal {@code Money}
   * attribute).
   */
  public int getPennies() {
    return pennies;
  }

  public MushObject setPennies(int pennies) {
    changed();
    this.pennies = pennies;
    return this;
  }

  /** C's {@code link}: for a player or thing, its home. */
  public DbRef getLink() {
    return link;
  }

  public MushObject setLink(DbRef link) {
    changed();
    this.link = link;
    return this;
  }

  /**
   * Derived from this object's own pattern attributes ({@code $}/{@code ^} text) by whoever matches
   * them ({@code mushcode.CommandPatterns}); dropped whenever a value with such text is set,
   * replaced or cleared -- writes to other attributes can't change it. Changes to what attribute
   * names resolve to are the cache's own business ({@code AttributeTable.version}); so must be
   * changes to a definition's flags, once anything can make them. Never saved.
   */
  private Object patternCache;

  /**
   * Whether {@code value} is text a pattern index would hold: starting with {@code $} or {@code ^}.
   */
  private static boolean isPattern(AttributeValue value) {
    if (value == null || value.text().isEmpty()) {
      return false;
    }
    char first = value.text().charAt(0);
    return first == '$' || first == '^';
  }

  /** See {@link #setPatternCache}; {@code null} after a pattern attribute changed. */
  public Object patternCache() {
    return patternCache;
  }

  /** Keeps {@code cache}, derived from this object's attributes, until one of them changes. */
  public void setPatternCache(Object cache) {
    patternCache = cache;
  }

  /**
   * Derived from which attributes this object has, not from their values, by {@code
   * mushcode.MatchingNames}; dropped whenever it gains or loses one. Never saved.
   */
  private Object nameCache;

  /** See {@link #setNameCache}; {@code null} after an attribute was added or removed. */
  public Object nameCache() {
    return nameCache;
  }

  /** Keeps {@code cache}, derived from which attributes this object has, until that changes. */
  public void setNameCache(Object cache) {
    nameCache = cache;
  }

  /** This object's own value for {@code attribute}, or {@code null} if it has none. */
  public AttributeValue getAttribute(AttributeDefinition attribute) {
    return attributes.get(attribute);
  }

  /**
   * Sets this object's own value for {@code attribute}; an empty text clears it instead, as C's
   * {@code atr_add} does. A new attribute goes at the end of the order, an existing one keeps its
   * place.
   */
  public MushObject setAttribute(AttributeDefinition attribute, AttributeValue value) {
    changed();
    if (value.text().isEmpty()) {
      return clearAttribute(attribute);
    }
    AttributeValue old = attributes.put(attribute, value);
    if (old == null) {
      nameCache = null;
    }
    if (isPattern(old) || isPattern(value)) {
      patternCache = null;
    }
    Flag marker = presenceFlag(attribute);
    if (marker != null) {
      addFlag(marker);
      if (attribute == BuiltinAttributes.DAILY && database != null) {
        database.dailyChanged(this, true);
      }
    }
    timeoutChanged(attribute);
    return this;
  }

  /** {@link #setAttribute(AttributeDefinition, AttributeValue)} with a plain value. */
  public MushObject setAttribute(AttributeDefinition attribute, String text) {
    return setAttribute(attribute, AttributeValue.of(text));
  }

  /** {@code atr_add_raw}/{@code atr_clr} on {@code A_TIMEOUT}: the connections read it again. */
  private void timeoutChanged(AttributeDefinition attribute) {
    if (attribute == BuiltinAttributes.TIMEOUT && database != null) {
      database.connections().reloadTimeout(this);
    }
  }

  /** Removes this object's own value for {@code attribute} ({@code atr_clr}). */
  public MushObject clearAttribute(AttributeDefinition attribute) {
    changed();
    AttributeValue old = attributes.remove(attribute);
    if (old != null) {
      nameCache = null;
    }
    if (isPattern(old)) {
      patternCache = null;
    }
    Flag marker = presenceFlag(attribute);
    if (marker != null) {
      removeFlag(marker);
      if (attribute == BuiltinAttributes.DAILY && database != null) {
        database.dailyChanged(this, false);
      }
    }
    timeoutChanged(attribute);
    return this;
  }

  /**
   * The flag {@code atr_add_raw}/{@code atr_clr} keep in step with having {@code attribute}: {@code
   * HAS_STARTUP}, {@code HAS_DAILY}, {@code HAS_FORWARDLIST}, {@code HAS_LISTEN}.
   */
  private static Flag presenceFlag(AttributeDefinition attribute) {
    if (attribute == BuiltinAttributes.STARTUP) {
      return Flag.HAS_STARTUP;
    } else if (attribute == BuiltinAttributes.DAILY) {
      return Flag.HAS_DAILY;
    } else if (attribute == BuiltinAttributes.FORWARDLIST) {
      return Flag.HAS_FORWARDLIST;
    } else if (attribute == BuiltinAttributes.LISTEN) {
      return Flag.HAS_LISTEN;
    }
    return null;
  }

  /** This object's own values, in C's per-object order; an unmodifiable view. */
  public Map<AttributeDefinition, AttributeValue> getAttributes() {
    return Collections.unmodifiableMap(attributes);
  }

  /**
   * This object's stack and x-variables (see {@link TransientState}: runtime-only, never saved),
   * created on first use. Readers that mustn't create it use {@link #findTransientState()}.
   */
  public TransientState getTransientState() {
    if (transientState == null) {
      transientState = new TransientState();
    }
    return transientState;
  }

  /**
   * Drops this object's stack, x-variables and structures ({@code destroy_obj}'s {@code stack_clr},
   * {@code xvars_clr} and {@code structure_clr}).
   */
  public void clearTransientState() {
    transientState = null;
  }

  /** {@link #getTransientState()} if this object has one yet, else {@code null}. */
  public TransientState findTransientState() {
    return transientState;
  }
}
