package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeScript;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.event.Level;

/**
 * Converts between the live model and the saved records -- the only code that knows both, so every
 * {@link Store} shares it.
 */
public final class Snapshots {

  private Snapshots() {}

  /** {@code object} as saved. Values of deleted attribute definitions are left out. */
  public static ObjectRecord record(Database db, MushObject object) {
    List<AttributeRecord> attributes = new ArrayList<>(object.getAttributes().size());
    for (Map.Entry<AttributeDefinition, AttributeValue> e : object.getAttributes().entrySet()) {
      AttributeDefinition definition = e.getKey();
      if (!db.attributes().isDefined(definition)) {
        continue; // unreachable by name, as in C
      }
      AttributeValue value = e.getValue();
      attributes.add(
          new AttributeRecord(
              definition.id(), value.text(), value.owner(), value.flags(), value.script() != null));
    }
    EnumSet<Flag> flags =
        object.getFlags().isEmpty()
            ? EnumSet.noneOf(Flag.class)
            : EnumSet.copyOf(object.getFlags());
    flags.remove(Flag.CONNECTED);
    return ObjectRecord.builder()
        .dbRef(object.getDbRef())
        .name(object.getName())
        .type(object.getType())
        .owner(object.getOwner())
        .parent(object.getParent())
        .zone(object.getZone())
        .location(object.getLocation())
        .contents(object.getContents())
        .exits(object.getExits())
        .next(object.getNext())
        .link(object.getLink())
        .pennies(object.getPennies())
        .flags(flags)
        .powers(object.getPowers())
        .attributes(attributes)
        .build();
  }

  /** The user-defined attributes as saved. */
  public static List<DefinitionRecord> definitions(Database db) {
    return db.attributes().userDefinitions().stream().map(Snapshots::record).toList();
  }

  /** Those of the attributes with these {@code ids} that are (still) defined, as saved. */
  static List<DefinitionRecord> definitions(Database db, Set<Integer> ids) {
    return ids.stream()
        .flatMap(id -> db.attributes().byId(id).stream())
        .map(Snapshots::record)
        .toList();
  }

  private static DefinitionRecord record(AttributeDefinition d) {
    return new DefinitionRecord(d.id(), d.name(), d.flags());
  }

  /** The objects whose dbref numbers are in {@code which}, as saved. */
  public static List<ObjectRecord> objects(Database db, BitSet which) {
    List<ObjectRecord> objects = new ArrayList<>(which.cardinality());
    for (int i = which.nextSetBit(0); i >= 0; i = which.nextSetBit(i + 1)) {
      MushObject object = db.get(i);
      if (object != null) {
        objects.add(record(db, object));
      }
    }
    return objects;
  }

  /** Every object, as saved. */
  public static List<ObjectRecord> objects(Database db) {
    BitSet all = new BitSet();
    all.set(0, db.top());
    return objects(db, all);
  }

  /**
   * Fills an empty {@code db} from a snapshot's definitions and objects, as {@code db_read} would:
   * no {@code @daily} entries (the server finds them at startup), the player index with the {@code
   * Alias} entries, no object marked as changed -- but those with values of attributes the snapshot
   * doesn't define: such values are left out (nothing could reach them) with a warning, and the
   * next dump drops them too, before a new attribute gets their number.
   *
   * @throws IllegalArgumentException if a record doesn't fit (a duplicate or invalid attribute
   *     definition, a dbref out of range)
   * @throws IllegalStateException if {@code db} isn't empty
   */
  public static void restore(
      Database db, List<DefinitionRecord> definitions, List<ObjectRecord> objects) {
    if (db.top() != 0) {
      throw new IllegalStateException("restoring into a database that has objects");
    }
    for (DefinitionRecord d : definitions) {
      AttributeDefinition defined =
          db.attributes().define(d.name(), d.id(), d.flags()).orElse(null);
      if (defined == null || defined.id() != d.id()) {
        throw new IllegalArgumentException("attribute definition " + d + " doesn't fit");
      }
    }
    List<MushObject> players = new ArrayList<>();
    BitSet incomplete = new BitSet();
    for (ObjectRecord r : objects) {
      MushObject object =
          new MushObject()
              .setDbRef(r.dbRef())
              .setName(r.name())
              .setType(r.type())
              .setOwner(r.owner())
              .setParent(r.parent())
              .setZone(r.zone())
              .setLocation(r.location())
              .setContents(r.contents())
              .setExits(r.exits())
              .setNext(r.next())
              .setLink(r.link())
              .setPennies(r.pennies())
              .setFlags(r.flags())
              .setPowers(r.powers());
      for (AttributeRecord a : r.attributes()) {
        AttributeDefinition definition = db.attributes().byId(a.attribute()).orElse(null);
        if (definition == null) {
          incomplete.set(r.dbRef().number());
          GameLog.at(db.config(), LogCategory.PROBLEMS, Level.WARN)
              .addKeyValue("object", r.dbRef())
              .addKeyValue("attribute", a.attribute())
              .log("a value of an attribute that isn't defined, left out");
          continue;
        }
        AttributeScript script = null;
        if (a.script()) {
          script =
              AttributeScript.decode(a.text())
                  .orElseThrow(
                      () ->
                          new IllegalStateException(
                              "#" + object.getDbRef().number() + ": unreadable script"));
        }
        object.setAttribute(definition, new AttributeValue(a.text(), a.owner(), a.flags(), script));
      }
      db.add(object);
      if (object.getType() == ObjectType.PLAYER) {
        players.add(object);
      }
    }
    for (MushObject player : players) {
      String alias = player.getAttributes().getOrDefault(BuiltinAttributes.ALIAS, EMPTY).text();
      if (!alias.isEmpty()) {
        db.addPlayerAlias(player, alias);
      }
    }
    db.attributes().clearChanged(db.attributes().changedDefinitions());
    db.clearChanged(db.changedObjects());
    db.markChanged(incomplete);
  }

  private static final AttributeValue EMPTY = AttributeValue.of("");
}
