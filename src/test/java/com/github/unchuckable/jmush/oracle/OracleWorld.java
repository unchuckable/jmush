package com.github.unchuckable.jmush.oracle;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The jmush side of a corpus file's declarative {@link OracleCorpus.World}, plus the placeholder
 * handling both sides share. The oracle side ({@link OracleFixtureRecorder}) realizes the same
 * declaration with real commands; both apply it in the same order: players, then things (each in
 * declaration order); then object flags, then parents, then every object's attributes in order.
 *
 * <p>Implicit state the oracle gives these objects is mirrored too: God and world players are
 * CONNECTED (they're logged in while cases run), and a thing owned by anyone but God is HALTED,
 * since {@code @chown} sets that.
 *
 * <p>Dbrefs differ between the two servers and between oracle runs, so cases never contain them:
 * inputs say {@code <<key>>} ({@link #substitute}), and outputs have world objects' dbrefs turned
 * back into {@code <<key>>} ({@link #normalize}) before they're recorded or compared. God (#1) is
 * the same everywhere and is left alone.
 */
final class OracleWorld {

  static final String GOD = "god";

  /** The oracle's #1 is named this; jmush's #1 gets the same name so {@code %n} matches. */
  static final String GOD_NAME = "Wizard";

  /** Fixed password for the persistent oracle test players. */
  static final String PLAYER_PASSWORD = "jmushtest";

  private static final Pattern PLACEHOLDER = Pattern.compile("<<(\\w+)>>");
  private static final Pattern DBREF = Pattern.compile("#(\\d+)");

  private final Map<String, DbRef> refs;
  private final Map<Integer, String> keysByNumber = new HashMap<>();

  OracleWorld(Map<String, DbRef> refs) {
    this.refs = refs;
    for (Map.Entry<String, DbRef> entry : refs.entrySet()) {
      if (!entry.getKey().equals(GOD)) {
        keysByNumber.put(entry.getValue().getNumber(), entry.getKey());
      }
    }
  }

  /** The oracle player name for world player {@code key}, e.g. {@code mortal} -> JmushMortal. */
  static String playerName(String key) {
    return "Jmush" + Character.toUpperCase(key.charAt(0)) + key.substring(1);
  }

  /** The oracle object name for world thing {@code key}. */
  static String thingName(String key) {
    return "JmushFixture_" + key;
  }

  DbRef ref(String key) {
    DbRef ref = refs.get(key);
    if (ref == null) {
      throw new IllegalArgumentException("unknown world object: " + key);
    }
    return ref;
  }

  /** Replaces every {@code <<key>>} with that object's dbref. */
  String substitute(String input) {
    Matcher m = PLACEHOLDER.matcher(input);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      m.appendReplacement(out, Matcher.quoteReplacement(ref(m.group(1)).toString()));
    }
    m.appendTail(out);
    return out.toString();
  }

  /** Replaces the dbref of every world object except God with {@code <<key>>}. */
  String normalize(String output) {
    Matcher m = DBREF.matcher(output);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String key = keysByNumber.get(Integer.parseInt(m.group(1)));
      m.appendReplacement(
          out, Matcher.quoteReplacement(key != null ? "<<" + key + ">>" : m.group()));
    }
    m.appendTail(out);
    return out.toString();
  }

  /** A jmush database realizing {@code world} ({@code null} means just God), with its objects. */
  record Built(Database database, Map<String, MushObject> objects, OracleWorld placeholders) {
    MushObject viewer(String as) {
      MushObject viewer = objects.get(as == null ? GOD : as);
      if (viewer == null) {
        throw new IllegalArgumentException("unknown viewer: " + as);
      }
      return viewer;
    }
  }

  /**
   * The oracle server's own configuration -- copies of its {@code netmush.conf}, {@code alias.conf}
   * and {@code compat.conf} under {@code src/test/resources/oracle/conf/} -- so jmush runs with
   * exactly the settings the fixtures were recorded under (e.g. {@code read_remote_name yes}, ~200
   * flag aliases), without needing {@code ../tinymush} at test time.
   */
  static MushConfig oracleConfig() {
    try {
      return ConfigLoader.load(
          Path.of(OracleWorld.class.getResource("/oracle/conf/netmush.conf").toURI()));
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final MushConfig ORACLE_CONFIG = oracleConfig();

  static Built build(OracleCorpus.World world) {
    Database db = new Database(ORACLE_CONFIG);
    Map<String, MushObject> objects = new LinkedHashMap<>();
    Map<String, DbRef> refs = new LinkedHashMap<>();
    MushObject god =
        new MushObject()
            .setDbRef(Database.GOD)
            .setOwner(Database.GOD)
            .setName(GOD_NAME)
            .setType(ObjectType.PLAYER)
            .addFlag(Flag.WIZARD)
            .addFlag(Flag.CONNECTED);
    db.add(god);
    objects.put(GOD, god);
    refs.put(GOD, god.getDbRef());
    if (world == null) {
      return new Built(db, objects, new OracleWorld(refs));
    }
    int next = 2;
    Map<String, OracleCorpus.ObjectSpec> players = orEmpty(world.players);
    Map<String, OracleCorpus.ObjectSpec> things = orEmpty(world.things);
    for (String key : players.keySet()) {
      DbRef ref = DbRef.of(next++);
      MushObject player =
          new MushObject()
              .setDbRef(ref)
              .setOwner(ref)
              .setName(playerName(key))
              .setType(ObjectType.PLAYER)
              // logged in while the recorder evaluates, as on the oracle
              .addFlag(Flag.CONNECTED);
      db.add(player);
      objects.put(key, player);
      refs.put(key, ref);
    }
    for (String key : things.keySet()) {
      DbRef ref = DbRef.of(next++);
      MushObject thing = new MushObject().setDbRef(ref).setName(thingName(key));
      db.add(thing);
      objects.put(key, thing);
      refs.put(key, ref);
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : things.entrySet()) {
      String owner = entry.getValue().owner == null ? GOD : entry.getValue().owner;
      objects.get(entry.getKey()).setOwner(require(objects, owner).getDbRef());
      if (!owner.equals(GOD)) {
        // the oracle side @chowns it, and @chown sets HALT (and strips flags/powers the world
        // only sets afterwards)
        objects.get(entry.getKey()).addFlag(Flag.HALTED);
      }
    }
    Map<String, OracleCorpus.ObjectSpec> all = new LinkedHashMap<>(players);
    all.putAll(things);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      for (String flag : orEmpty(entry.getValue().flags)) {
        objects.get(entry.getKey()).addFlag(Flag.valueOf(flag.toUpperCase(Locale.ROOT)));
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      if (entry.getValue().parent != null) {
        objects.get(entry.getKey()).setParent(require(objects, entry.getValue().parent).getDbRef());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      MushObject target = objects.get(entry.getKey());
      for (OracleCorpus.AttributeSpec spec : orEmpty(entry.getValue().attributes)) {
        AttributeDefinition definition =
            db.attributes()
                .getOrCreate(spec.name)
                .orElseThrow(() -> new IllegalArgumentException("bad attribute: " + spec.name));
        String setter =
            setter(spec, entry.getKey(), entry.getValue(), players.containsKey(entry.getKey()));
        Set<AttributeFlag> flags = EnumSet.noneOf(AttributeFlag.class);
        for (String flag : orEmpty(spec.flags)) {
          flags.add(AttributeFlag.valueOf(flag.toUpperCase(Locale.ROOT)));
        }
        target.setAttribute(
            definition,
            AttributeValue.builder()
                .text(spec.text == null ? "" : spec.text)
                .flags(flags)
                .setterOwner(require(objects, setter).getOwner())
                .objectOwner(target.getOwner())
                .build());
      }
    }
    return new Built(db, objects, new OracleWorld(refs));
  }

  /** Who sets an attribute: {@code setBy}, else the object's owner (a player sets its own). */
  static String setter(
      OracleCorpus.AttributeSpec spec,
      String objectKey,
      OracleCorpus.ObjectSpec object,
      boolean isPlayer) {
    if (spec.setBy != null) {
      return spec.setBy;
    }
    if (isPlayer) {
      return objectKey;
    }
    return object.owner == null ? GOD : object.owner;
  }

  private static MushObject require(Map<String, MushObject> objects, String key) {
    MushObject object = objects.get(key);
    if (object == null) {
      throw new IllegalArgumentException("unknown world object: " + key);
    }
    return object;
  }

  static <K, V> Map<K, V> orEmpty(Map<K, V> map) {
    return map == null ? Map.of() : map;
  }

  static <T> List<T> orEmpty(List<T> list) {
    return list == null ? List.of() : list;
  }
}
