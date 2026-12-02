package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.MushConfig.Diagnostic;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * The object graph plus its {@link AttributeTable} and the server {@link MushConfig} -- C's {@code
 * db[]}, attribute tables and {@code mudconf}. An in-memory first slice of Phase 2's persistence
 * interface: objects by dbref, nothing more yet. Like C's {@code db[]}, objects sit in an array
 * indexed by dbref number (dbrefs are dense), so a lookup is an index, with no key object to make
 * or hash -- it runs on every object reference softcode follows.
 *
 * <p>On construction the config's {@code attr_alias} entries are added to the attribute table and
 * its {@code flag_alias} entries checked; aliases C would reject (unknown target, or a name that's
 * already taken) are reported to the config's diagnostics and ignored.
 */
public final class Database {

  /** {@code GOD}: object #1, which no permission check restricts. */
  public static final DbRef GOD = DbRef.of(1);

  private final ArrayList<MushObject> objects = new ArrayList<>();
  private int count;
  private final AttributeTable attributes = new AttributeTable();
  private final MushConfig config;
  private final TextRules text;
  private final Map<String, Flag> flagAliases = new HashMap<>();
  private RandomGenerator random = RandomGenerator.of("L64X128MixRandom");
  private Clock clock = Clock.systemDefaultZone();
  private Instant startTime = clock.instant();
  private Instant restartTime = startTime;
  private int restarts;

  /** A database running with C's default configuration. */
  public Database() {
    this(MushConfig.defaults());
  }

  public Database(MushConfig config) {
    this.config = config;
    this.text =
        switch (config.textMode()) {
          case COMPATIBLE -> TextRules.COMPATIBLE;
          case UNICODE ->
              throw new UnsupportedOperationException("text_mode unicode isn't implemented yet");
        };
    for (Map.Entry<String, String> alias : config.attributeAliases().entrySet()) {
      if (!attributes.addAlias(alias.getKey(), alias.getValue())) {
        config.report(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("attr_alias")
                .detail(
                    alias.getKey()
                        + " -> "
                        + alias.getValue()
                        + ": unknown built-in attribute, or name taken")
                .source(config.sourceOf("attr_alias " + alias.getKey()).orElse(null))
                .build());
      }
    }
    for (Map.Entry<String, String> alias : config.flagAliases().entrySet()) {
      Optional<Flag> target = Flag.forName(alias.getValue());
      if (target.isEmpty() || Flag.forName(alias.getKey()).isPresent()) {
        config.report(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("flag_alias")
                .detail(
                    alias.getKey() + " -> " + alias.getValue() + ": unknown flag, or name taken")
                .source(config.sourceOf("flag_alias " + alias.getKey()).orElse(null))
                .build());
      } else {
        flagAliases.put(alias.getKey(), target.get());
      }
    }
  }

  /**
   * How text behaves on this server ({@code text_mode}): {@link TextRules#COMPATIBLE} unless
   * configured otherwise.
   */
  public TextRules text() {
    return text;
  }

  /**
   * The game's source of randomness ({@code rand()}, {@code shuffle()}, ...): a Java generator, not
   * a port of C's {@code random()}/{@code makerandom()} -- only the results' ranges and uniformity
   * are observable. Seeded from entropy unless replaced with {@link #setRandom}.
   */
  public RandomGenerator random() {
    return random;
  }

  /**
   * The game's clock: {@code secs()}/{@code time()} read it once per command, and its zone is the
   * server's local time (C's {@code localtime}/{@code ctime}). The system clock and zone unless
   * replaced with {@link #setClock}.
   */
  public Clock clock() {
    return clock;
  }

  /** Replaces {@link #clock()}, e.g. with a fixed clock or another zone for a test. */
  public Database setClock(Clock clock) {
    this.clock = clock;
    return this;
  }

  /**
   * When the server started ({@code mudstate.start_time}, {@code starttime()}). For now this is
   * when the database was created; it moves to the server's state once there is a server.
   */
  public Instant startTime() {
    return startTime;
  }

  /** When the server last restarted ({@code restarttime()}); the start time until then. */
  public Instant restartTime() {
    return restartTime;
  }

  /** How many times the server has restarted ({@code restarts()}). */
  public int restarts() {
    return restarts;
  }

  /**
   * Records the server's start, restart time and restart count (for tests, and later the server).
   */
  public Database setStartTimes(Instant start, Instant restart, int restartCount) {
    this.startTime = start;
    this.restartTime = restart;
    this.restarts = restartCount;
    return this;
  }

  /** Replaces {@link #random()}, e.g. with a seeded generator for a reproducible test. */
  public Database setRandom(RandomGenerator random) {
    this.random = random;
    return this;
  }

  public MushConfig config() {
    return config;
  }

  /** {@code find_flag}: a flag by exact C name or {@code flag_alias}, case-insensitive. */
  public Optional<Flag> flagByName(String name) {
    Optional<Flag> flag = Flag.forName(name);
    return flag.isPresent() ? flag : Optional.ofNullable(flagAliases.get(CLocale.toLower(name)));
  }

  /** Adds (or replaces) {@code object} under its dbref, which must not be negative. */
  public Database add(MushObject object) {
    int number = object.getDbRef().getNumber();
    if (number < 0) {
      throw new IllegalArgumentException("not a storable dbref: " + object.getDbRef());
    }
    while (objects.size() <= number) {
      objects.add(null);
    }
    if (objects.set(number, object) == null) {
      count++;
    }
    return this;
  }

  /** The object with {@code ref}, or {@code null}. */
  public MushObject get(DbRef ref) {
    return get(ref.getNumber());
  }

  /** The object with dbref number {@code number}, or {@code null} -- no {@link DbRef} needed. */
  public MushObject get(int number) {
    return number >= 0 && number < objects.size() ? objects.get(number) : null;
  }

  /** How many objects there are. */
  public int size() {
    return count;
  }

  /** All objects, by ascending dbref (a snapshot). */
  /**
   * One past the highest dbref number in use (C's {@code mudstate.db_top}): {@link #get(int)} over
   * {@code 0} to {@code top() - 1} walks every object in ascending order without copying, unlike
   * {@link #objects()}.
   */
  public int top() {
    return objects.size();
  }

  public List<MushObject> objects() {
    List<MushObject> all = new ArrayList<>(count);
    for (MushObject object : objects) {
      if (object != null) {
        all.add(object);
      }
    }
    return all;
  }

  /** C's {@code Good_obj}: an existing object whose type isn't garbage. */
  public boolean isGood(DbRef ref) {
    MushObject object = get(ref);
    return object != null && object.getType().isGood();
  }

  public AttributeTable attributes() {
    return attributes;
  }
}
