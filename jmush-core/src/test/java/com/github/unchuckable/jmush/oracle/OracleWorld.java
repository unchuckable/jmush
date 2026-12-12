package com.github.unchuckable.jmush.oracle;

import com.github.unchuckable.jmush.command.HelpFiles;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Perspective;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.mushcode.Locks;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The jmush side of a corpus file's declarative {@link OracleCorpus.World}, plus the placeholder
 * handling both sides share. The oracle side ({@link OracleFixtureRecorder}) realizes the same
 * declaration with real commands; both apply it in the same order: players, then rooms, then things
 * (each in declaration order); then owners, object flags, parents, locations, homes; then the exits
 * (each opened in its source and linked, then their owners, flags and parents); and every object's
 * attributes in order.
 *
 * <p>Implicit state the oracle gives these objects is mirrored too: God and world players are
 * CONNECTED (they're logged in while cases run), and a thing owned by anyone but God is HALTED,
 * since {@code @chown} sets that. Limbo (#0) is a room owned by God; God and the world players are
 * in it, homed there, world players first in declaration order (the oracle side teleports them
 * there, so they head its contents -- but Limbo also holds players outside the world on the oracle,
 * so cases shouldn't list Limbo's contents). Things start in God's inventory, newest first, homed
 * in Limbo, as {@code create()} leaves them. Exits can't be teleported, so the oracle side
 * teleports God into each exit's source to open it there and back to Limbo afterwards, which puts
 * God first in Limbo's contents when there are exits.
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

  /** A world player's pennies unless its spec says otherwise (the oracle's starting money). */
  static final int PLAYER_MONEY = 150;

  private static final Pattern PLACEHOLDER = Pattern.compile("<<(\\w+)>>");
  private static final Pattern DBREF = Pattern.compile("#(\\d+)");

  /**
   * A dbref, or the bare number {@code @dig} reports ({@code "... created with room number 57."}).
   */
  private static final Pattern CREATED =
      Pattern.compile("#(\\d+)|(?<=created with room number )(\\d+)");

  private final Map<String, DbRef> refs;
  private final Map<Integer, String> keysByNumber = new HashMap<>();

  OracleWorld(Map<String, DbRef> refs) {
    this.refs = refs;
    for (Map.Entry<String, DbRef> entry : refs.entrySet()) {
      if (!entry.getKey().equals(GOD)) {
        keysByNumber.put(entry.getValue().number(), entry.getKey());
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

  /** The name of non-player world object {@code key}: its declared {@code name}, else default. */
  static String objectName(String key, OracleCorpus.ObjectSpec spec) {
    if (spec.name == null) {
      return thingName(key);
    }
    if (spec.name.isBlank() || spec.name.contains(",")) {
      throw new IllegalArgumentException("unusable name for " + key + ": " + spec.name);
    }
    return spec.name;
  }

  /**
   * {@link #objectName} as the server ends up with it: the oracle receives names (and attribute
   * text) over a connection, through {@code process_input}'s filter, so jmush's copy of the world
   * is built from the filtered text too.
   */
  static String typedObjectName(String key, OracleCorpus.ObjectSpec spec) {
    return TextRules.COMPATIBLE.filterInput(objectName(key, spec));
  }

  DbRef ref(String key) {
    DbRef ref = refs.get(key);
    if (ref == null) {
      throw new IllegalArgumentException("unknown world object: " + key);
    }
    return ref;
  }

  /** A world player's pennies: its spec's {@code money}, else {@link #PLAYER_MONEY}. */
  static int playerMoney(OracleCorpus.ObjectSpec spec) {
    return spec.money != null ? spec.money : PLAYER_MONEY;
  }

  /**
   * Replaces the dbrefs of objects a case created ({@code isNew}) with {@code <<new1>>}, {@code
   * <<new2>>}, ... in order of first appearance -- their numbers differ between the oracle (which
   * reuses destroyed objects') and jmush.
   */
  static String normalizeCreated(String text, java.util.function.IntPredicate isNew) {
    Map<Integer, String> names = new LinkedHashMap<>();
    Matcher m = CREATED.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String replacement = m.group();
      try {
        int number = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
        if (isNew.test(number)) {
          replacement = names.computeIfAbsent(number, n -> "<<new" + (names.size() + 1) + ">>");
        }
      } catch (NumberFormatException tooLong) {
        // not a dbref anyone made
      }
      m.appendReplacement(out, Matcher.quoteReplacement(replacement));
    }
    m.appendTail(out);
    return out.toString();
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
      // a number past int range can't be a world dbref (softcode can still print one)
      String digits = m.group(1);
      String key = digits.length() > 9 ? null : keysByNumber.get(Integer.parseInt(digits));
      m.appendReplacement(
          out, Matcher.quoteReplacement(key != null ? "<<" + key + ">>" : m.group()));
    }
    m.appendTail(out);
    return out.toString();
  }

  /** A jmush database realizing {@code world} ({@code null} means just God), with its objects. */
  /**
   * Who watches a command case: the actor first, then every world player in declaration order, then
   * God (each once).
   */
  static List<String> viewerKeys(OracleCorpus.World world, String actor) {
    LinkedHashSet<String> keys = new LinkedHashSet<>();
    keys.add(actor);
    if (world != null) {
      keys.addAll(orEmpty(world.players).keySet());
    }
    keys.add(GOD);
    return List.copyOf(keys);
  }

  /**
   * A command case's recorded form: per command, a {@code > command} line, then each viewer's
   * received lines as {@code key| line} (viewers who got nothing are left out); then the check's
   * output lines as {@code = line}. {@code received} has one map per command, viewer key to the
   * text received (lines separated by CRLF, no final one).
   */
  static String transcript(
      List<String> commands, List<Map<String, String>> received, String check) {
    List<String> lines = new ArrayList<>();
    for (int i = 0; i < commands.size(); i++) {
      lines.add("> " + commands.get(i));
      for (Map.Entry<String, String> viewer : received.get(i).entrySet()) {
        if (!viewer.getValue().isEmpty()) {
          for (String line : viewer.getValue().split("\r\n", -1)) {
            lines.add(viewer.getKey() + "| " + line);
          }
        }
      }
    }
    if (check != null) {
      for (String line : check.split("\r\n", -1)) {
        lines.add("= " + line);
      }
    }
    return String.join("\n", lines);
  }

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
   * flag aliases), without needing {@code ../tinymush} at test time. Loaded once.
   */
  static final MushConfig ORACLE_CONFIG = loadOracleConfig();

  /** The oracle's help files (copies of its {@code text/*.txt}), read once, when first needed. */
  private static final class OracleHelp {
    static final HelpFiles FILES = load();

    private static HelpFiles load() {
      try {
        return HelpFiles.load(ORACLE_CONFIG, OracleCorpus.classpathResource("/oracle"));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  private static MushConfig loadOracleConfig() {
    try {
      return ConfigLoader.load(OracleCorpus.classpathResource("/oracle/conf/netmush.conf"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The oracle host's local time zone (its {@code /etc/localtime}), which C's {@code ctime} uses:
   * jmush runs the corpus in it whatever zone the build machine has. The recorder checks it against
   * the live oracle ({@link OracleWorldSession#realize}); update it if the oracle moves.
   */
  static final ZoneId ORACLE_ZONE = ZoneId.of("Europe/Berlin");

  /** The oracle's #0, where players start and the default home. */
  static final DbRef LIMBO = DbRef.of(0);

  /**
   * The seed of every case's random generator. C's outcomes are random where jmush's are, and the
   * recorded one is whatever the oracle drew -- mostly the likely one (e.g. no {@code
   * machine_command_cost} penny, which a queued command costs one time in 64). A fixed seed keeps
   * jmush's side repeatable; with this one no case draws the unlikely outcome.
   */
  static final long RANDOM_SEED = 0;

  static Built build(OracleCorpus.World world) {
    Database db =
        // a configuration of its own per case: @admin changes it at runtime
        new Database(loadOracleConfig())
            .setClock(Clock.system(ORACLE_ZONE))
            .setRandom(new Random(RANDOM_SEED));
    OracleHelp.FILES.attach(db);
    Map<String, MushObject> objects = new LinkedHashMap<>();
    Map<String, DbRef> refs = new LinkedHashMap<>();
    MushObject limbo =
        new MushObject()
            .setDbRef(LIMBO)
            .setOwner(Database.GOD)
            .setName("Limbo")
            .setType(ObjectType.ROOM);
    db.add(limbo);
    MushObject god =
        new MushObject()
            .setDbRef(Database.GOD)
            .setOwner(Database.GOD)
            .setName(GOD_NAME)
            .setType(ObjectType.PLAYER)
            .setLink(LIMBO)
            .addFlag(Flag.WIZARD)
            .addFlag(Flag.CONNECTED);
    db.add(god);
    Locations.move(db, god, LIMBO);
    objects.put(GOD, god);
    refs.put(GOD, god.getDbRef());
    if (world == null) {
      return new Built(db, objects, new OracleWorld(refs));
    }
    int next = 2;
    Map<String, OracleCorpus.ObjectSpec> players = orEmpty(world.players);
    Map<String, OracleCorpus.ObjectSpec> rooms = orEmpty(world.rooms);
    Map<String, OracleCorpus.ObjectSpec> things = orEmpty(world.things);
    Map<String, OracleCorpus.ObjectSpec> nonPlayers = new LinkedHashMap<>(rooms);
    nonPlayers.putAll(things);
    nonPlayers.putAll(orEmpty(world.exits));
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : nonPlayers.entrySet()) {
      if (entry.getValue().money != null) {
        throw new IllegalArgumentException("only players have money: " + entry.getKey());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : players.entrySet()) {
      if (entry.getValue().name != null) {
        throw new IllegalArgumentException("players keep their names: " + entry.getKey());
      }
    }
    for (String key : players.keySet()) {
      DbRef ref = DbRef.of(next++);
      MushObject player =
          new MushObject()
              .setDbRef(ref)
              .setOwner(ref)
              .setName(playerName(key))
              .setType(ObjectType.PLAYER)
              .setLink(LIMBO)
              .setPennies(playerMoney(players.get(key)))
              // logged in while the recorder evaluates, as on the oracle
              .addFlag(Flag.CONNECTED);
      db.add(player);
      Players.setPassword(player, PLAYER_PASSWORD);
      // the oracle side teleports each world player to Limbo, in order, so they head its contents
      Locations.move(db, player, LIMBO);
      objects.put(key, player);
      refs.put(key, ref);
    }
    for (String key : rooms.keySet()) {
      DbRef ref = DbRef.of(next++);
      MushObject room =
          new MushObject()
              .setDbRef(ref)
              .setOwner(Database.GOD)
              .setName(typedObjectName(key, rooms.get(key)))
              .setType(ObjectType.ROOM);
      db.add(room);
      objects.put(key, room);
      refs.put(key, ref);
    }
    for (String key : things.keySet()) {
      DbRef ref = DbRef.of(next++);
      // create() homes a thing at its creator's location and puts it in the creator's inventory
      MushObject thing =
          new MushObject()
              .setDbRef(ref)
              .setName(typedObjectName(key, things.get(key)))
              .setLink(LIMBO)
              // create(name,): the minimum cost, so worth its endowment
              .setPennies(Money.endowment(db, db.config().createMinCost()));
      db.add(thing);
      Locations.move(db, thing, god.getDbRef());
      objects.put(key, thing);
      refs.put(key, ref);
    }
    Map<String, OracleCorpus.ObjectSpec> owned = new LinkedHashMap<>(rooms);
    owned.putAll(things);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : owned.entrySet()) {
      String owner = entry.getValue().owner == null ? GOD : entry.getValue().owner;
      objects.get(entry.getKey()).setOwner(require(objects, owner).getDbRef());
      if (!owner.equals(GOD)) {
        // the oracle side @chowns it, and @chown sets HALT (and strips flags/powers the world
        // only sets afterwards)
        objects.get(entry.getKey()).addFlag(Flag.HALTED);
      }
    }
    Map<String, OracleCorpus.ObjectSpec> all = new LinkedHashMap<>(players);
    all.putAll(rooms);
    all.putAll(things);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      // @chzone, before the flags: nothing a world sets is stripped then
      if (entry.getValue().zone != null) {
        objects.get(entry.getKey()).setZone(require(objects, entry.getValue().zone).getDbRef());
      }
    }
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
      if (entry.getValue().location != null) {
        if (rooms.containsKey(entry.getKey())) {
          throw new IllegalArgumentException("a room has no location: " + entry.getKey());
        }
        Locations.move(
            db,
            objects.get(entry.getKey()),
            require(objects, entry.getValue().location).getDbRef());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      if (entry.getValue().home != null) {
        MushObject object = objects.get(entry.getKey());
        DbRef home = require(objects, entry.getValue().home).getDbRef();
        if (object.getType() == ObjectType.ROOM) {
          object.setLocation(home); // a room's dropto
        } else {
          object.setLink(home);
        }
      }
    }
    Map<String, OracleCorpus.ObjectSpec> exits = orEmpty(world.exits);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : exits.entrySet()) {
      OracleCorpus.ObjectSpec spec = entry.getValue();
      if (spec.location != null || spec.home != null || spec.zone != null || spec.source == null) {
        throw new IllegalArgumentException(
            "an exit has a source (and maybe a destination), no location or home: "
                + entry.getKey());
      }
      DbRef ref = DbRef.of(next++);
      MushObject exit =
          new MushObject()
              .setDbRef(ref)
              .setOwner(Database.GOD)
              .setName(typedObjectName(entry.getKey(), spec))
              .setType(ObjectType.EXIT)
              .setLocation(
                  spec.destination == null
                      ? DbRef.NOTHING
                      : require(objects, spec.destination).getDbRef());
      db.add(exit);
      Locations.addExit(require(objects, spec.source), exit);
      objects.put(entry.getKey(), exit);
      refs.put(entry.getKey(), ref);
    }
    if (!exits.isEmpty()) {
      // the oracle side opened them from inside each source and brought God back afterwards
      Locations.move(db, god, LIMBO);
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : exits.entrySet()) {
      MushObject exit = objects.get(entry.getKey());
      String owner = entry.getValue().owner;
      if (owner != null && !owner.equals(GOD)) {
        exit.setOwner(require(objects, owner).getDbRef()).addFlag(Flag.HALTED);
      }
      for (String flag : orEmpty(entry.getValue().flags)) {
        exit.addFlag(Flag.valueOf(flag.toUpperCase(Locale.ROOT)));
      }
      if (entry.getValue().parent != null) {
        exit.setParent(require(objects, entry.getValue().parent).getDbRef());
      }
    }
    all.putAll(exits);
    OracleWorld placeholders = new OracleWorld(refs);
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
                .text(
                    spec.text == null
                        ? ""
                        : TextRules.COMPATIBLE.filterInput(placeholders.substitute(spec.text)))
                .flags(flags)
                .setterOwner(require(objects, setter).getOwner())
                .objectOwner(target.getOwner())
                .build());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      MushObject target = objects.get(entry.getKey());
      for (Map.Entry<String, String> lock : orEmpty(entry.getValue().locks).entrySet()) {
        MushObject setter =
            require(
                objects,
                ownerKey(entry.getKey(), entry.getValue(), players.containsKey(entry.getKey())));
        String typed = TextRules.COMPATIBLE.filterInput(placeholders.substitute(lock.getValue()));
        AttributeDefinition lockAttribute = Locks.lockType(lock.getKey());
        Boolexp key =
            Boolexp.parse(Perspective.withoutLocks(db), setter, typed, false, message -> {});
        if (lockAttribute == null || key == null) {
          throw new IllegalArgumentException(
              "lock " + lock.getKey() + " on " + entry.getKey() + " doesn't parse: " + typed);
        }
        // after the attributes: a key can only name user attributes that exist (atr_str)
        // @lock stores the key raw (atr_add_raw): no recorded owner, no flags
        target.setAttribute(
            lockAttribute, AttributeValue.builder().text(Boolexp.unparseStored(db, key)).build());
      }
    }
    return new Built(db, objects, placeholders);
  }

  /**
   * The key of an object's owner -- who {@code @lock}s it and, by default, sets its attributes (a
   * player owns itself).
   */
  static String ownerKey(String objectKey, OracleCorpus.ObjectSpec object, boolean isPlayer) {
    if (isPlayer) {
      return objectKey;
    }
    return object.owner == null ? GOD : object.owner;
  }

  /** Who sets an attribute: {@code setBy}, else the object's owner ({@link #ownerKey}). */
  static String setter(
      OracleCorpus.AttributeSpec spec,
      String objectKey,
      OracleCorpus.ObjectSpec object,
      boolean isPlayer) {
    return spec.setBy != null ? spec.setBy : ownerKey(objectKey, object, isPlayer);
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
