package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.MushConfig.Diagnostic;
import com.github.unchuckable.jmush.config.ProductionPatch;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/**
 * The object graph plus its {@link AttributeTable} and the server {@link MushConfig} -- C's {@code
 * db[]}, attribute tables and {@code mudconf}. An in-memory first slice of Phase 2's persistence
 * interface: objects by dbref, nothing more yet. Like C's {@code db[]}, objects sit in an array
 * indexed by dbref number (dbrefs are dense), so a lookup is an index, with no key object to make
 * or hash -- it runs on every object reference softcode follows.
 *
 * <p>Players are also indexed by name, like C's {@code player_htab}, so {@code *player} lookups
 * ({@link #playerByName}, {@link #connectedPlayers}) don't scan the database. The index follows the
 * objects: {@link MushObject} reports name, type and CONNECTED changes to the database it was
 * {@link #add}ed to.
 *
 * <p>On construction the config's {@code attr_alias} entries are added to the attribute table and
 * its {@code flag_alias} entries checked; aliases C would reject (unknown target, or a name that's
 * already taken) are reported to the config's diagnostics and ignored.
 */
public final class Database {

  /** {@code GOD}: object #1, which no permission check restricts. */
  public static final DbRef GOD = DbRef.of(1);

  /**
   * The highest dbref number {@link #add} accepts, so a corrupt import (say {@code #2000000000})
   * can't make the object array grow until memory runs out. Far beyond any real game's size.
   */
  public static final int MAX_DBREF = (1 << 24) - 1;

  private final ArrayList<MushObject> objects = new ArrayList<>();
  private int count;
  private final AttributeTable attributes = new AttributeTable();
  private final MushConfig config;
  private final TextRules text;
  private final Map<String, Flag> flagAliases = new HashMap<>();
  private final EnumMap<DefaultFlags, Set<Flag>> defaultFlags = new EnumMap<>(DefaultFlags.class);
  private final PlayerIndex players;
  // mudstate.doing_hdr: the WHO list's column header
  private String doingHeader = DEFAULT_DOING_HEADER;
  private RandomGenerator random = RandomGenerator.of("L64X128MixRandom");
  private Clock clock = Clock.systemDefaultZone();
  private Instant startTime = clock.instant();
  private Instant restartTime = startTime;
  private int restarts;
  private Connections connections = Connections.NONE;
  private final CommandQueue queue = new CommandQueue();
  private final CronTable cron = new CronTable();
  private Dumps dumps = Dumps.NONE;
  // the objects changed since the last dump, by dbref number
  private final BitSet changed = new BitSet();
  // mudstate.freelist: clean garbage for create_obj to reuse, chained through Link, lowest first
  private DbRef freelist = DbRef.NOTHING;

  // mudconf.control_flags: cf_init's "everything but God monitoring"
  private final EnumSet<ControlFlag> controlFlags =
      EnumSet.complementOf(EnumSet.of(ControlFlag.GOD_MONITORING));

  // mudstate.markbits
  private final BitSet marks = new BitSet();

  /**
   * Production's {@code SAVE_INVOKER} {@code %@}: the executor that last called {@code u()} and
   * friends, anywhere in the game -- runtime state, never saved.
   */
  private DbRef invoker = DbRef.of(0);

  /** A database running with C's default configuration. */
  public Database() {
    this(MushConfig.defaults());
  }

  /** Per-game state of other parts of the server (modules), by type. */
  private final Map<Class<?>, Object> extensions = new HashMap<>();

  /**
   * The state kept for {@code type} ({@link #setExtension}), or {@code null}. For subsystems
   * outside the model -- modules -- that live as long as the game's database.
   */
  public <T> T extension(Class<T> type) {
    return type.cast(extensions.get(type));
  }

  /** Keeps {@code value} as the database's {@code type} state. */
  public <T> void setExtension(Class<T> type, T value) {
    extensions.put(type, type.cast(value));
  }

  public Database(MushConfig config) {
    this.config = config;
    this.text =
        switch (config.textMode()) {
          case COMPATIBLE -> TextRules.COMPATIBLE;
          case UNICODE ->
              throw new UnsupportedOperationException("text_mode unicode isn't implemented yet");
        };
    this.players = new PlayerIndex(this, text);
    for (AttributeDefinition patchAttribute : PatchAttributes.enabled(config)) {
      attributes.enablePatchAttribute(patchAttribute);
    }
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
    for (MushConfig.AccessLine line : config.lines("flag_name")) {
      nameFlag(
          line.value(),
          detail ->
              config.report(
                  Diagnostic.builder()
                      .kind(Diagnostic.Kind.INVALID_VALUE)
                      .directive("flag_name")
                      .detail(line.value() + ": " + detail)
                      .source(line.source())
                      .build()));
    }
    for (Map.Entry<String, String> alias : config.flagAliases().entrySet()) {
      Optional<Flag> target = flagByName(alias.getValue());
      if (target.isEmpty() || flagByName(alias.getKey()).isPresent()) {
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
    for (DefaultFlags which : DefaultFlags.values()) {
      defaultFlags.put(which, which.cDefault());
      for (MushConfig.AccessLine line : config.lines(which.directive())) {
        setDefaultFlags(
            which,
            line.value(),
            detail ->
                config.report(
                    Diagnostic.builder()
                        .kind(Diagnostic.Kind.INVALID_VALUE)
                        .directive(which.directive())
                        .detail(line.value() + ": " + detail)
                        .source(line.source())
                        .build()));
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

  /** Whether a global control flag is on ({@code mudconf.control_flags}). */
  public boolean isEnabled(ControlFlag flag) {
    return controlFlags.contains(flag);
  }

  /** {@code @enable}/{@code @disable}: switches a global control flag. */
  public void setEnabled(ControlFlag flag, boolean on) {
    if (on) {
      controlFlags.add(flag);
    } else {
      controlFlags.remove(flag);
    }
  }

  /**
   * The mark bits ({@code mudstate.markbits}), by dbref: {@code @mark} sets them and {@code
   * @apply_marked} reads them; {@code @dbck}'s walks use them too, as in C. A recycled dbref keeps
   * its bit.
   */
  public BitSet marks() {
    return marks;
  }

  /**
   * {@code Mark_all}/{@code Unmark_all}: every bit up to the next multiple of eight past the last
   * object -- C sets whole bytes, so objects created later in that byte start marked.
   */
  public void markAll(boolean on) {
    marks.set(0, (top() + 7) & ~7, on);
  }

  /**
   * Marks {@code object} as changed since the last dump: its setters call this, so a dump writes
   * only what changed. Ignored for an object that isn't this database's.
   */
  void markChanged(MushObject object) {
    int number = object.getDbRef().number();
    if (number >= 0 && get(number) == object) {
      changed.set(number);
    }
  }

  /** Where {@code @dump}, checkpoints and shutdown save this database ({@link Dumps#NONE}). */
  public Dumps dumps() {
    return dumps;
  }

  public void setDumps(Dumps dumps) {
    this.dumps = dumps;
  }

  /** The dbref numbers of the objects changed since the last dump; a copy. */
  public BitSet changedObjects() {
    return (BitSet) changed.clone();
  }

  /** Marks the objects numbered in {@code numbers} as changed since the last dump. */
  public void markChanged(BitSet numbers) {
    changed.or(numbers);
  }

  /** Forgets the changes in {@code saved}, which a dump has taken. */
  public void clearChanged(BitSet saved) {
    changed.andNot(saved);
  }

  /** {@code cron_head}: the {@code @cron} and {@code @daily} schedule. */
  public CronTable cron() {
    return cron;
  }

  /**
   * {@code atr_add_raw}/{@code atr_clr} on {@code A_DAILY}: a new value replaces the object's
   * {@code @daily} entry with one at {@code events_daily_hour}; clearing it drops the entry.
   */
  void dailyChanged(MushObject object, boolean present) {
    if (get(object.getDbRef()) != object) {
      return;
    }
    cron.clear(object.getDbRef(), BuiltinAttributes.DAILY);
    if (present) {
      cron.add(object.getDbRef(), BuiltinAttributes.DAILY, dailyTime(), message -> {});
    }
  }

  /** {@code "0 <events_daily_hour> * * *"}: when {@code @daily} attributes run. */
  public String dailyTime() {
    return "0 " + config.eventsDailyHour() + " * * *";
  }

  /** The command queue ({@code mudstate}'s queues): runtime state, never saved. */
  public CommandQueue queue() {
    return queue;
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

  /** The running server's connections ({@link Connections#NONE} without one). */
  public Connections connections() {
    return connections;
  }

  /** Attaches a server's connections. */
  public Database setConnections(Connections connections) {
    this.connections = connections;
    return this;
  }

  /**
   * {@code %@} with production's {@code SAVE_INVOKER} patch: the executor that last called {@code
   * u()}, {@code ulocal()}, {@code eval()} or {@code get_eval()} on an attribute it could read, or
   * an {@code @function}. Game-wide and never restored, as on production. Starts as {@code #0}
   * (guess: C's zeroed {@code mudstate}).
   */
  public DbRef invoker() {
    return invoker;
  }

  /** Records {@code caller} as {@link #invoker}, if the patch is on. */
  public void recordInvoker(MushObject caller) {
    if (config.patchEnabled(ProductionPatch.SAVE_INVOKER)) {
      invoker = caller.getDbRef();
    }
  }

  public MushConfig config() {
    return config;
  }

  /** {@code Time_Used}, in nanoseconds, by dbref number ({@code @timecheck}); never saved. */
  private long[] timeUsed = new long[0];

  /** {@code mudstate.cpu_count_from}: when the time counters were last cleared. */
  private Instant timeCountFrom = clock.instant();

  /** Adds {@code nanos} to what {@code object}'s queued commands took. */
  public void addTimeUsed(DbRef object, long nanos) {
    int n = object.number();
    if (n < 0) {
      return;
    }
    if (n >= timeUsed.length) {
      timeUsed = Arrays.copyOf(timeUsed, Math.max(n + 1, timeUsed.length * 2));
    }
    timeUsed[n] += Math.max(0, nanos);
  }

  /** What object number {@code n}'s queued commands took, in nanoseconds. */
  public long timeUsed(int n) {
    return n >= 0 && n < timeUsed.length ? timeUsed[n] : 0;
  }

  /** Clears {@code n}'s counter (a destroyed object's, or {@code @timecheck/reset}'s). */
  public void clearTimeUsed(int n) {
    if (n >= 0 && n < timeUsed.length) {
      timeUsed[n] = 0;
    }
  }

  public Instant timeCountFrom() {
    return timeCountFrom;
  }

  public void setTimeCountFrom(Instant from) {
    this.timeCountFrom = from;
  }

  /** A configured flag set ({@code player_flags}, ..., {@code stripped_flags}). */
  public Set<Flag> defaultFlags(DefaultFlags which) {
    return Collections.unmodifiableSet(defaultFlags.get(which));
  }

  /**
   * The configured parent of new objects of {@code type} ({@code room_parent}, ...); as in C it may
   * be an object that doesn't exist.
   */
  public DbRef defaultParent(ObjectType type) {
    return DbRef.of(
        switch (type) {
          case ROOM -> config.roomParent();
          case EXIT -> config.exitParent();
          case PLAYER -> config.playerParent();
          default -> config.thingParent();
        });
  }

  /**
   * {@code cf_set_flags}: {@code value}'s space- or tab-separated flag names (aliases too) replace
   * {@code which} -- at the first known name, so a line of unknown names keeps the old set; an
   * empty line clears it. Unknown names go to {@code tell} as "Entry X not found". Returns C's
   * status: 0, 1 (some unknown) or -1 (all unknown).
   */
  public int setDefaultFlags(DefaultFlags which, String value, Consumer<String> tell) {
    int success = 0;
    int failure = 0;
    Set<Flag> set = defaultFlags.get(which);
    for (String word : CLocale.toLower(value).split("[ \t]+")) {
      if (word.isEmpty()) {
        continue;
      }
      Optional<Flag> flag = flagByName(word);
      if (flag.isPresent()) {
        if (success == 0) {
          set = EnumSet.noneOf(Flag.class);
        }
        set.add(flag.get());
        success++;
      } else {
        tell.accept("Entry " + word + " not found");
        failure++;
      }
    }
    if (success == 0 && failure == 0) {
      defaultFlags.put(which, EnumSet.noneOf(Flag.class));
      return 0;
    }
    defaultFlags.put(which, set);
    if (success > 0) {
      return failure == 0 ? 0 : 1;
    }
    return -1;
  }

  /**
   * {@code flag_alias} at runtime ({@code cf_alias} into {@code flags_htab}): {@code alias}
   * (lowercased) becomes another name for {@code flag} -- unless it already names a flag or an
   * alias, as C's {@code hashadd} refuses.
   *
   * @return whether it was added
   */
  public boolean addFlagAlias(String alias, Flag flag) {
    String key = CLocale.toLower(alias);
    if (flagByName(key).isPresent()) {
      return false;
    }
    flagAliases.put(key, flag);
    return true;
  }

  /** The names {@code flag_name} gave. */
  private final Map<Flag, String> flagNames = new EnumMap<>(Flag.class);

  /** What {@code flag} is called: C's name, or {@code flag_name}'s. */
  public String nameOf(Flag flag) {
    return flagNames.getOrDefault(flag, flag.name());
  }

  // cf_flag_name: with its underscore, a name fits 31 characters
  private static final int MAX_FLAG_NAME = 31;

  /**
   * {@code flag_name} ({@code cf_flag_name}): {@code <letter> <name>} calls the flag of that letter
   * {@code _<NAME>}; its earlier names go on working. Meant for the marker flags 0 to 9, but as C
   * reads any other single character as the number 0 and then looks the character up, it renames
   * every flag. What C logs goes to {@code tell}. Returns C's status, 0 or -1.
   */
  public int nameFlag(String value, Consumer<String> tell) {
    List<String> words = new ArrayList<>();
    for (String word : MushConfig.ALIAS_SEPARATORS.split(value)) {
      if (!word.isEmpty()) {
        words.add(word);
      }
    }
    String letter = words.isEmpty() ? "(null)" : words.get(0);
    if (letter.length() != 1) {
      tell.accept("Not a marker flag " + letter + " not found");
      return -1;
    }
    Optional<Flag> flag = Flag.forSymbol(letter.charAt(0));
    if (flag.isEmpty()) {
      tell.accept("Marker flag " + letter + " not found");
      return -1;
    }
    String name = words.size() < 2 ? "(null)" : words.get(1);
    if (name.length() >= MAX_FLAG_NAME) {
      // C goes on with the name it has just freed
      tell.accept("Marker flag name too long: " + name);
      return -1;
    }
    for (int i = 0; i < name.length(); i++) {
      if (!CLocale.isAlnum(name.charAt(i)) && name.charAt(i) != '_') {
        tell.accept("Illegal marker flag name: " + name);
        return -1;
      }
    }
    if (!addFlagAlias("_" + name, flag.get())) {
      tell.accept("Marker flag name in use: " + name);
      return -1;
    }
    flagNames.put(flag.get(), "_" + CLocale.toUpper(name));
    return 0;
  }

  private final Map<Flag, Flag.Setter> flagSetters = new EnumMap<>(Flag.class);
  private final Map<Power, Flag.Setter> powerSetters = new EnumMap<>(Power.class);

  /** Who may set {@code flag}: its own rule, or {@code flag_access}'s. */
  public Flag.Setter setterOf(Flag flag) {
    return flagSetters.getOrDefault(flag, flag.setter());
  }

  /** {@code flag_access}. */
  public void setSetter(Flag flag, Flag.Setter setter) {
    flagSetters.put(flag, setter);
  }

  /** Who may give {@code power}: its own rule, or {@code power_access}'s. */
  public Flag.Setter setterOf(Power power) {
    return powerSetters.getOrDefault(power, power.setter());
  }

  /** {@code power_access}. */
  public void setSetter(Power power, Flag.Setter setter) {
    powerSetters.put(power, setter);
  }

  /** {@code find_flag}: a flag by exact C name or {@code flag_alias}, case-insensitive. */
  public Optional<Flag> flagByName(String name) {
    Optional<Flag> flag = Flag.forName(name);
    return flag.isPresent() ? flag : Optional.ofNullable(flagAliases.get(CLocale.toLower(name)));
  }

  /**
   * Adds (or replaces) {@code object} under its dbref, which must be between {@code 0} and {@link
   * #MAX_DBREF}.
   */
  public Database add(MushObject object) {
    int number = object.getDbRef().number();
    if (number < 0 || number > MAX_DBREF) {
      throw new IllegalArgumentException("not a storable dbref: " + object.getDbRef());
    }
    while (objects.size() <= number) {
      objects.add(null);
    }
    MushObject replaced = objects.set(number, object);
    if (replaced == null) {
      count++;
    } else if (replaced != object) {
      replaced.setDatabase(null);
      playerIndexChanged(replaced);
    }
    object.setDatabase(this);
    playerIndexChanged(object);
    changed.set(number);
    return this;
  }

  /**
   * {@code lookup_player}'s {@code player_htab} lookup: the player named {@code name} (ignoring
   * case), or {@code null}. If several players share a name -- which C's {@code @name} prevents,
   * but a test may set up -- the one with the lowest dbref.
   */
  public MushObject playerByName(String name) {
    return players.byName(name);
  }

  /**
   * {@code add_player_name(player, alias)} for an {@code @alias}: files {@code player} under {@code
   * alias} too. A name or alias already held by a player fails, unless it's {@code player}'s own
   * (then nothing changes); a player's earlier alias is dropped.
   */
  public boolean addPlayerAlias(MushObject player, String alias) {
    return players.addAlias(player, alias);
  }

  /** {@code delete_player_name(player, alias)}: removes the alias if it's {@code player}'s. */
  public void removePlayerAlias(MushObject player, String alias) {
    players.removeAlias(player, alias);
  }

  /** {@code mudstate.doing_hdr}'s initial value. */
  public static final String DEFAULT_DOING_HEADER = "Doing";

  /** {@code mudstate.doing_hdr}: the WHO list's header over the {@code @doing} column. */
  public String doingHeader() {
    return doingHeader;
  }

  /** Sets {@link #doingHeader} ({@code @doing/header}). */
  public void setDoingHeader(String header) {
    this.doingHeader = header;
  }

  /**
   * The connected players (CONNECTED flag), in no particular order -- what C's {@code
   * find_connected_name} walks; an unmodifiable view.
   */
  public Set<MushObject> connectedPlayers() {
    return players.connected();
  }

  /** Re-files {@code object} after a change to its name, type or flags, or to being in here. */
  void playerIndexChanged(MushObject object) {
    players.changed(object);
  }

  /** The object with {@code ref}, or {@code null}. */
  public MushObject get(DbRef ref) {
    return get(ref.number());
  }

  /** The object with dbref number {@code number}, or {@code null} -- no {@link DbRef} needed. */
  public MushObject get(int number) {
    return number >= 0 && number < objects.size() ? objects.get(number) : null;
  }

  /** How many objects there are. */
  public int size() {
    return count;
  }

  /**
   * One past the highest dbref number in use (C's {@code mudstate.db_top}): {@link #get(int)} over
   * {@code 0} to {@code top() - 1} walks every object in ascending order.
   */
  public int top() {
    return objects.size();
  }

  /**
   * {@code IS_CLEAN}: garbage that {@code destroy_obj} left as it leaves it -- GOING, owned by God,
   * in no list.
   */
  public static boolean isClean(MushObject x) {
    return x != null
        && x.getType() == ObjectType.GARBAGE
        && x.hasFlag(Flag.GOING)
        && x.getLocation().equals(DbRef.NOTHING)
        && x.getContents().equals(DbRef.NOTHING)
        && x.getExits().equals(DbRef.NOTHING)
        && x.getNext().equals(DbRef.NOTHING)
        && x.getOwner().equals(GOD);
  }

  /**
   * {@code make_freelist} ({@code @dbck}'s first step): every clean garbage object, lowest dbref
   * first, chained through its link.
   */
  public void makeFreelist() {
    freelist = DbRef.NOTHING;
    for (int i = top() - 1; i >= 0; i--) {
      MushObject x = get(i);
      if (isClean(x)) {
        x.setLink(freelist);
        freelist = x.getDbRef();
      }
    }
  }

  /**
   * {@code create_obj}'s first check: the database has reached {@code building_limit} and there's
   * no garbage to reuse.
   */
  public boolean buildingLimitReached() {
    return top() + 1 >= config.buildingLimit() && freelist.equals(DbRef.NOTHING);
  }

  /**
   * {@code create_obj}'s pick of a dbref for a new object: the freelist's head if it is still clean
   * (else the freelist is dropped), otherwise the next one past the top. The caller adds the object
   * under it.
   */
  public DbRef newObjectRef() {
    return takeObjectRef();
  }

  /**
   * The next object {@link #newObjectRef} would hand out from the freelist ({@code
   * mudstate.freelist}), or {@link DbRef#NOTHING} when it's empty: what {@code @stats} reports.
   */
  public DbRef freelistHead() {
    return freelist;
  }

  /** Puts {@code head} at the head of the freelist ({@code @freelist}; the caller relinks). */
  public void setFreelistHead(DbRef head) {
    freelist = head;
  }

  private DbRef takeObjectRef() {
    if (!freelist.equals(DbRef.NOTHING)) {
      MushObject head = get(freelist);
      if (isClean(head)) {
        freelist = head.getLink();
        return head.getDbRef();
      }
      freelist = DbRef.NOTHING;
    }
    return DbRef.of(top());
  }

  /** C's {@code Good_obj}: an existing object whose type isn't garbage. */
  public boolean isGood(DbRef ref) {
    return MushObject.isGood(get(ref));
  }

  public AttributeTable attributes() {
    return attributes;
  }
}
