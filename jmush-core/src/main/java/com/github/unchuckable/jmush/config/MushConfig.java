package com.github.unchuckable.jmush.config;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.clib.ModifyBits;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The server configuration jmush honors, from {@code netmush.conf} (see {@link ConfigLoader}) or
 * C's defaults ({@link #defaults()}). Typed getters for the directives implemented so far; every
 * other directive is still read and classified (see {@link #diagnostics()}) so nothing in a real
 * config file is silently lost.
 *
 * <p>The honored directives are one table ({@link Setting}): its rows drive applying a directive,
 * {@link #display} ({@code config()}) and {@link #describe()}. Values are applied by C's handler
 * rules: {@code cf_bool}'s prefix words, {@code cf_int}'s cap check and 64-bit {@code sscanf("%d")}
 * (which wraps: {@code 4294967298} is {@code 2}), {@code cf_string}'s truncation to its buffer
 * (catalog {@code extra}, e.g. {@code mud_name} keeps 63 characters). Booleans are stored as C's
 * {@code int}s.
 *
 * <p>For debugging, each set value remembers where it came from ({@link #sourceOf}), and {@link
 * #describe()} renders the honored settings with their defaults, sources and C's descriptions. The
 * alias tables ({@code flag_alias}, {@code attr_alias}, {@code function_alias}) are kept as written
 * and resolved by their consumers, which also report targets that don't exist.
 *
 * <p>jmush's own directives have a description in the table instead of a catalog entry: {@code
 * text_mode}; and, outside the table, one boolean per production patch ({@link ProductionPatch}: a
 * {@code -D} flag of the production build, named after it in lowercase, default off = vanilla; see
 * DESIGN.md's production patches). {@link #describe()} lists both; {@code config()} shows the patch
 * switches (as {@code cf_bool}s) but not {@code text_mode}, which no C build has.
 */
public final class MushConfig {

  /** Where a value came from. */
  public record Source(String file, int line) {
    @Override
    public String toString() {
      return file + ":" + line;
    }
  }

  /** Something worth knowing about the configuration, without changing behavior. */
  public record Diagnostic(Kind kind, String directive, String detail, Source source) {
    public enum Kind {
      /** Not a TinyMUSH 3.0 directive at all -- C would log "Config directive not found". */
      UNKNOWN_DIRECTIVE,
      /**
       * A real C directive jmush doesn't implement yet; its value is recorded but has no effect.
       */
      NOT_HONORED,
      /** A value C would reject, cut or read differently (C's behavior is kept). */
      INVALID_VALUE,
      /**
       * An {@code include}d file couldn't be read -- or wasn't: an include cycle, too deep a
       * nesting or too many includes (limits C doesn't have, see {@link ConfigLoader}).
       */
      INCLUDE_FAILED,
      /** An alias whose target doesn't exist (in C, or not yet in jmush), or that's shadowed. */
      ALIAS_PROBLEM,
      /**
       * A line C never reads: a file's last line without a newline ({@code cf_include}'s {@code
       * fgets}/{@code feof} loop stops before it). jmush skips it too.
       */
      IGNORED_LINE,
      /**
       * A {@code module} line naming a module that wasn't found (or found twice), or one whose
       * installation failed.
       */
      MODULE_PROBLEM
    }

    @Override
    public String toString() {
      return kind + " " + directive + (detail.isEmpty() ? "" : ": " + detail) + " (" + source + ")";
    }

    public static Builder builder() {
      return new Builder();
    }

    /** {@code detail} defaults to {@code ""}, {@code source} to {@code null} (unknown). */
    public static final class Builder {
      private Kind kind;
      private String directive;
      private String detail = "";
      private Source source;

      private Builder() {}

      public Builder kind(Kind kind) {
        this.kind = kind;
        return this;
      }

      public Builder directive(String directive) {
        this.directive = directive;
        return this;
      }

      public Builder detail(String detail) {
        this.detail = detail;
        return this;
      }

      public Builder source(Source source) {
        this.source = source;
        return this;
      }

      public Diagnostic build() {
        return new Diagnostic(
            Objects.requireNonNull(kind, "kind"),
            Objects.requireNonNull(directive, "directive"),
            detail,
            source);
      }
    }
  }

  /** A directive's value as {@code config()} shows it ({@code null}: not a displayable kind). */
  public record ConfigValue(ConfigDirective directive, String value) {}

  /** How an honored directive's value is read and stored. */
  private enum Kind {
    /** {@code cf_bool}, stored as C's {@code int} 0/1. */
    BOOL,
    /** {@code cf_int}. */
    INT,
    /** {@code cf_string}. */
    STRING,
    /** jmush's {@code text_mode}. */
    TEXT_MODE
  }

  /**
   * The directives jmush honors -- one row each, with C's default ({@code cf_init}, checked against
   * the catalog by the tests) and, for jmush's own directives, a description.
   */
  private enum Setting {
    READ_REMOTE_NAME("read_remote_name", Kind.BOOL, "0"),
    READ_REMOTE_DESC("read_remote_desc", Kind.BOOL, "0"),
    SWITCH_DEFAULT_ALL("switch_default_all", Kind.BOOL, "1"),
    ADDCOMMANDS_MATCH_BLINDLY("addcommands_match_blindly", Kind.BOOL, "1"),
    ADDCOMMANDS_OBEY_STOP("addcommands_obey_stop", Kind.BOOL, "0"),
    ADDCOMMANDS_OBEY_USELOCKS("addcommands_obey_uselocks", Kind.BOOL, "0"),
    PUBLIC_FLAGS("public_flags", Kind.BOOL, "1"),
    LATTR_DEFAULT_OLDSTYLE("lattr_default_oldstyle", Kind.BOOL, "0"),
    FUNCTION_INVOCATION_LIMIT("function_invocation_limit", Kind.INT, "2500"),
    FUNCTION_RECURSION_LIMIT("function_recursion_limit", Kind.INT, "50"),
    PARENT_RECURSION_LIMIT("parent_recursion_limit", Kind.INT, "10"),
    NOTIFY_RECURSION_LIMIT("notify_recursion_limit", Kind.INT, "20"),
    LOCK_RECURSION_LIMIT("lock_recursion_limit", Kind.INT, "20"),
    MUD_NAME("mud_name", Kind.STRING, "TinyMUSH"),
    DARK_SLEEPERS("dark_sleepers", Kind.BOOL, "1"),
    SEE_OWNED_DARK("see_owned_dark", Kind.BOOL, "1"),
    HAVE_ZONES("have_zones", Kind.BOOL, "1"),
    EXAMINE_FLAGS("examine_flags", Kind.BOOL, "1"),
    TRACE_TOPDOWN("trace_topdown", Kind.BOOL, "1"),
    SEARCH_COST("search_cost", Kind.INT, "100"),
    PAGE_COST("page_cost", Kind.INT, "10"),
    PAGE_REQUIRES_EQUALS("page_requires_equals", Kind.BOOL, "0"),
    KILL_MIN_COST("kill_min_cost", Kind.INT, "10"),
    KILL_MAX_COST("kill_max_cost", Kind.INT, "100"),
    KILL_GUARANTEE_COST("kill_guarantee_cost", Kind.INT, "100"),
    SWEEP_DARK("sweep_dark", Kind.BOOL, "0"),
    EVENTS_DAILY_HOUR("events_daily_hour", Kind.INT, "7"),
    TRACE_OUTPUT_LIMIT("trace_output_limit", Kind.INT, "200"),
    USE_GLOBAL_ACONN("use_global_aconn", Kind.BOOL, "1"),
    REQUIRE_CMDS_FLAG("require_cmds_flag", Kind.BOOL, "1"),
    MATCH_OWN_COMMANDS("match_own_commands", Kind.BOOL, "0"),
    PLAYER_MATCH_OWN_COMMANDS("player_match_own_commands", Kind.BOOL, "0"),
    LOCAL_MASTER_ROOMS("local_master_rooms", Kind.BOOL, "1"),
    GLOBAL_ACONN_USELOCKS("global_aconn_uselocks", Kind.BOOL, "0"),
    ZONE_RECURSION_LIMIT("zone_recursion_limit", Kind.INT, "20"),
    STACK_LIMIT("stack_limit", Kind.INT, "50"),
    OUTPUT_LIMIT("output_limit", Kind.INT, "16384"),
    VARIABLES_LIMIT("variables_limit", Kind.INT, "50"),
    STRUCTURE_LIMIT("structure_limit", Kind.INT, "100"),
    INSTANCE_LIMIT("instance_limit", Kind.INT, "100"),
    NO_AMBIGUOUS_MATCH("no_ambiguous_match", Kind.BOOL, "0"),
    ANSI_COLORS("ansi_colors", Kind.BOOL, "1"),
    SPACE_COMPRESS("space_compress", Kind.BOOL, "1"),
    PLAYER_LISTEN("player_listen", Kind.BOOL, "0"),
    PEMIT_ANY_OBJECT("pemit_any_object", Kind.BOOL, "0"),
    ROBOT_SPEECH("robot_speech", Kind.BOOL, "1"),
    QUIET_WHISPER("quiet_whisper", Kind.BOOL, "1"),
    PEMIT_FAR_PLAYERS("pemit_far_players", Kind.BOOL, "0"),
    PORT("port", Kind.INT, "6250"),
    TIMESLICE("timeslice", Kind.INT, "1000"),
    COMMAND_QUOTA_MAX("command_quota_max", Kind.INT, "100"),
    COMMAND_QUOTA_INCREMENT("command_quota_increment", Kind.INT, "1"),
    RETRY_LIMIT("retry_limit", Kind.INT, "3"),
    MAX_PLAYERS("max_players", Kind.INT, "-1"),
    SITE_CHARS("site_chars", Kind.INT, "25"),
    PLAYER_STARTING_ROOM("player_starting_room", Kind.INT, "0"),
    PLAYER_STARTING_HOME("player_starting_home", Kind.INT, "-1"),
    PLAYER_NAME_SPACES("player_name_spaces", Kind.BOOL, "1"),
    CONNECT_FILE("connect_file", Kind.STRING, "text/connect.txt"),
    MOTD_FILE("motd_file", Kind.STRING, "text/motd.txt"),
    WIZARD_MOTD_FILE("wizard_motd_file", Kind.STRING, "text/wizmotd.txt"),
    NEWUSER_FILE("newuser_file", Kind.STRING, "text/newuser.txt"),
    QUIT_FILE("quit_file", Kind.STRING, "text/quit.txt"),
    DOWN_FILE("down_file", Kind.STRING, "text/down.txt"),
    FULL_FILE("full_file", Kind.STRING, "text/full.txt"),
    DOWN_MOTD_MESSAGE("down_motd_message", Kind.STRING, ""),
    FULL_MOTD_MESSAGE("full_motd_message", Kind.STRING, ""),
    MOTD_MESSAGE("motd_message", Kind.STRING, ""),
    HTML_CONNECT_FILE("html_connect_file", Kind.STRING, "text/htmlconn.txt"),
    BADSITE_FILE("badsite_file", Kind.STRING, "text/badsite.txt"),
    CONNECT_REG_FILE("connect_reg_file", Kind.STRING, "text/register.txt"),
    REGISTER_CREATE_FILE("register_create_file", Kind.STRING, "text/create_reg.txt"),
    GUEST_FILE("guest_file", Kind.STRING, "text/guest.txt"),
    GUEST_CHAR_NUM("guest_char_num", Kind.INT, "-1"),
    GUEST_NUKER("guest_nuker", Kind.INT, "1"),
    NUMBER_GUESTS("number_guests", Kind.INT, "30"),
    GUEST_PREFIX("guest_prefix", Kind.STRING, "Guest"),
    GUEST_STARTING_ROOM("guest_starting_room", Kind.INT, "-1"),
    PUEBLO_MESSAGE("pueblo_message", Kind.STRING, "</xch_mudtext><img xch_mode=html><tt>"),
    WIZARD_MOTD_MESSAGE("wizard_motd_message", Kind.STRING, ""),
    STARTING_MONEY("starting_money", Kind.INT, "0"),
    CREATE_MIN_COST("create_min_cost", Kind.INT, "10"),
    CREATE_MAX_COST("create_max_cost", Kind.INT, "505"),
    SACRIFICE_FACTOR("sacrifice_factor", Kind.INT, "5"),
    SACRIFICE_ADJUST("sacrifice_adjust", Kind.INT, "-1"),
    LINK_COST("link_cost", Kind.INT, "1"),
    EARN_LIMIT("earn_limit", Kind.INT, "10000"),
    OPEN_COST("open_cost", Kind.INT, "1"),
    DIG_COST("dig_cost", Kind.INT, "10"),
    CLONE_COPIES_COST("clone_copies_cost", Kind.BOOL, "0"),
    INSTANT_RECYCLE("instant_recycle", Kind.BOOL, "1"),
    UNOWNED_SAFE("unowned_safe", Kind.BOOL, "0"),
    CHECK_INTERVAL("check_interval", Kind.INT, "600"),
    CHECK_OFFSET("check_offset", Kind.INT, "300"),
    BOOLEANS_OLDSTYLE("booleans_oldstyle", Kind.BOOL, "0"),
    EXAMINE_PUBLIC_ATTRS("examine_public_attrs", Kind.BOOL, "1"),
    EXIT_CALLS_MOVE("exit_calls_move", Kind.BOOL, "0"),
    FIND_MONEY_CHANCE("find_money_chance", Kind.INT, "0"),
    INDENT_DESC("indent_desc", Kind.BOOL, "0"),
    OBJEVAL_REQUIRES_CONTROL("objeval_requires_control", Kind.BOOL, "0"),
    SAFER_PASSWORDS("safer_passwords", Kind.BOOL, "0"),
    IDLE_TIMEOUT("idle_timeout", Kind.INT, "3600"),
    CONN_TIMEOUT("conn_timeout", Kind.INT, "120"),
    IDLE_INTERVAL("idle_interval", Kind.INT, "60"),
    IDLE_WIZ_DARK("idle_wiz_dark", Kind.BOOL, "0"),
    DUMP_INTERVAL("dump_interval", Kind.INT, "3600"),
    DUMP_OFFSET("dump_offset", Kind.INT, "0"),
    DUMP_MESSAGE("dump_message", Kind.STRING, ""),
    POSTDUMP_MESSAGE("postdump_message", Kind.STRING, ""),
    SNAPSHOT_DATABASE(
        "snapshot_database",
        Kind.STRING,
        "data/jmush.db",
        "jmush only: the database file the server loads at startup and dumps into (relative to"
            + " the game directory); C flatfiles go through the jmush-flatfile tool"),
    RELAY_LISTEN(
        "relay_listen",
        Kind.STRING,
        "",
        "jmush only: where the server listens for its relay, which keeps players connected across"
            + " @restart: address:port, or a port on 127.0.0.1; empty: no relay"),
    RELAY_SECRET_FILE(
        "relay_secret_file",
        Kind.STRING,
        "",
        "jmush only: the file (relative to the game directory) with the secret the server shares"
            + " with its relay, at least 16 characters; relay_listen needs it"),
    HTTP_LISTEN(
        "http_listen",
        Kind.STRING,
        "",
        "jmush only: where the server answers HTTP (GET /health, and the routes of modules such as"
            + " http): address:port, or a port on 127.0.0.1; empty: no HTTP"),
    ROBOT_COST("robot_cost", Kind.INT, "1000"),
    QUOTAS("quotas", Kind.BOOL, "0"),
    TYPED_QUOTAS("typed_quotas", Kind.BOOL, "0"),
    ROOM_QUOTA("room_quota", Kind.INT, "1"),
    EXIT_QUOTA("exit_quota", Kind.INT, "1"),
    THING_QUOTA("thing_quota", Kind.INT, "1"),
    PLAYER_QUOTA("player_quota", Kind.INT, "1"),
    STARTING_QUOTA("starting_quota", Kind.INT, "20"),
    STARTING_ROOM_QUOTA("starting_room_quota", Kind.INT, "20"),
    STARTING_EXIT_QUOTA("starting_exit_quota", Kind.INT, "20"),
    STARTING_THING_QUOTA("starting_thing_quota", Kind.INT, "20"),
    STARTING_PLAYER_QUOTA("starting_player_quota", Kind.INT, "20"),
    MONEY_NAME_PLURAL("money_name_plural", Kind.STRING, "pennies"),
    MONEY_NAME_SINGULAR("money_name_singular", Kind.STRING, "penny"),
    BUILDING_LIMIT("building_limit", Kind.INT, "50000"),
    AUTOZONE("autozone", Kind.BOOL, "1"),
    DEFAULT_HOME("default_home", Kind.INT, "-1"),
    WIZARD_OBEYS_LINKLOCK("wizard_obeys_linklock", Kind.BOOL, "0"),
    QUIET_LOOK("quiet_look", Kind.BOOL, "1"),
    LOOK_OBEY_TERSE("look_obey_terse", Kind.BOOL, "1"),
    TERSE_SHOWS_CONTENTS("terse_shows_contents", Kind.BOOL, "1"),
    TERSE_SHOWS_EXITS("terse_shows_exits", Kind.BOOL, "1"),
    TERSE_SHOWS_MOVE_MESSAGES("terse_shows_move_messages", Kind.BOOL, "1"),
    FORMAT_CONTENTS("format_contents", Kind.BOOL, "1"),
    FORMAT_EXITS("format_exits", Kind.BOOL, "1"),
    DARK_ACTIONS("dark_actions", Kind.BOOL, "0"),
    FIXED_HOME_MESSAGE("fixed_home_message", Kind.STRING, ""),
    FIXED_TEL_MESSAGE("fixed_tel_message", Kind.STRING, ""),
    FASCIST_TELEPORT("fascist_teleport", Kind.BOOL, "0"),
    MOVE_MATCH_MORE("move_match_more", Kind.BOOL, "0"),
    MASTER_ROOM("master_room", Kind.INT, "-1"),
    WAIT_COST("wait_cost", Kind.INT, "10"),
    MACHINE_COMMAND_COST("machine_command_cost", Kind.INT, "64"),
    PLAYER_QUEUE_LIMIT("player_queue_limit", Kind.INT, "100"),
    QUEUE_IDLE_CHUNK("queue_idle_chunk", Kind.INT, "10"),
    QUEUE_ACTIVE_CHUNK("queue_active_chunk", Kind.INT, "10"),
    COMSYS_BUG(
        "comsys_bug",
        Kind.INT,
        "-1",
        "jmush only, production patch COMSYS_BUG: the object whose COMSYSHOOK every channel"
            + " message evaluates, the channel as %0 and the line as %1 (comsys module; -1: none,"
            + " the patch off)"),
    NEWBIE_CHANNEL(
        "newbie_channel",
        Kind.STRING,
        "",
        "jmush only, production patch NEWBIE_CHANNEL: the channel new players join besides"
            + " public_channel (comsys module; empty: none, the patch off)"),
    NEWBIE_CALIAS(
        "newbie_calias",
        Kind.STRING,
        "new",
        "jmush only, production patch NEWBIE_CHANNEL: the alias new players get for"
            + " newbie_channel"),
    MOVEHOOK_BEFORE(
        "movehook_before",
        Kind.INT,
        "-1",
        "jmush only, production patch MOVEHOOK: the object whose MOVEBEFOREHOOK every move of a"
            + " thing or player evaluates first (-1: none; needs the movehook switch)"),
    MOVEHOOK_AFTER(
        "movehook_after",
        Kind.INT,
        "-1",
        "jmush only, production patch MOVEHOOK: the object whose MOVEAFTERHOOK every move of a"
            + " thing or player evaluates afterwards (-1: none; needs the movehook switch)"),
    MODULE_DIRECTORY(
        "module_directory",
        Kind.STRING,
        "modules",
        "jmush only: where module jars are looked for, relative to the game directory (see the"
            + " module directive)"),
    ISOLATED_REGISTERS(
        "isolated_registers",
        Kind.BOOL,
        "0",
        "jmush only: typed commands start with empty %q registers and leave none behind (off: as"
            + " TinyMUSH, they share the registers left over since the queue last ran)"),
    TEXT_MODE(
        "text_mode",
        Kind.TEXT_MODE,
        "compatible",
        "jmush only: compatible (ISO-8859-1, C-locale character rules, as TinyMUSH) or unicode"
            + " (planned)");

    private static final Map<String, Setting> BY_NAME = new HashMap<>();

    static {
      for (Setting setting : values()) {
        BY_NAME.put(setting.directive, setting);
      }
    }

    final String directive;
    final Kind kind;
    final String cDefault;

    /** jmush's own directives' description ({@link ConfigDirectives} only knows C's); else null. */
    final String jmushDescription;

    Setting(String directive, Kind kind, String cDefault) {
      this(directive, kind, cDefault, null);
    }

    Setting(String directive, Kind kind, String cDefault, String jmushDescription) {
      this.directive = directive;
      this.kind = kind;
      this.cDefault = cDefault;
      this.jmushDescription = jmushDescription;
    }
  }

  /** An entry of one of {@code conf.c}'s option tables: name, {@code minmatch} length, value. */
  private record OptionWord(String word, int minLength, int value) {}

  // cf_bool's bool_names, in C's order: the first one the value abbreviates wins
  private static final List<OptionWord> BOOL_WORDS =
      List.of(
          new OptionWord("true", 1, 1),
          new OptionWord("false", 1, 0),
          new OptionWord("yes", 1, 1),
          new OptionWord("no", 1, 0),
          new OptionWord("1", 1, 1),
          new OptionWord("0", 1, 0));

  // signal_action's sigactions_nametab: 1 for exit
  private static final List<OptionWord> SIGNAL_ACTIONS =
      List.of(new OptionWord("exit", 3, 1), new OptionWord("default", 1, 0));

  /**
   * The separators C's {@code strtok} uses on alias and site lines: space, tab, {@code =} and
   * comma.
   */
  public static final Pattern ALIAS_SEPARATORS = Pattern.compile("[ \\t=,]+");

  /** int and bool settings by {@link Setting} ordinal (booleans as C's 0/1). */
  private final int[] ints = new int[Setting.values().length];

  /** string settings by {@link Setting} ordinal. */
  private final String[] strings = new String[Setting.values().length];

  private TextMode textMode = TextMode.COMPATIBLE;

  /** The production patches switched on; none by default. */
  private final Set<ProductionPatch> patches = EnumSet.noneOf(ProductionPatch.class);

  private final Map<String, String> flagAliases = new LinkedHashMap<>();
  private final Map<String, String> attributeAliases = new LinkedHashMap<>();
  private final Map<String, String> functionAliases = new LinkedHashMap<>();
  private final Map<String, String> commandAliases = new LinkedHashMap<>();
  private final List<AccessLine> commandAccess = new ArrayList<>();
  private final List<SiteRule> accessSites = new ArrayList<>();
  private final List<SiteRule> suspectSites = new ArrayList<>();
  // C's main() adds help and wizhelp (raw) before it reads the config
  private final List<HelpFileLine> helpFiles =
      new ArrayList<>(
          List.of(
              new HelpFileLine("help", "text/help", true, null),
              new HelpFileLine("wizhelp", "text/wizhelp", true, null)));
  private final Map<String, Source> sources = new LinkedHashMap<>();
  private final Map<String, String> unhonoredValues = new LinkedHashMap<>();
  private boolean signalActionExit;

  /** Values of directives neither C nor jmush knows -- unless a module claims them. */
  private final Map<String, String> unknownValues = new HashMap<>();

  /** The {@code module} lines' names, in order, with where each was given. */
  private final Map<String, Source> modules = new LinkedHashMap<>();

  /**
   * C's switches for built-in subsystems that are modules in jmush ({@code have_comsys}: the comsys
   * module): {@link #display} shows {@code 0} unless the module has claimed the directive, i.e. is
   * enabled -- then the module reads it, and the file can still turn the subsystem off.
   */
  private static final Set<String> SUBSYSTEM_SWITCHES = Set.of("have_comsys", "have_mailer");

  /** Directives modules have claimed ({@link #claim}), with their descriptions. */
  private final Map<String, String> claimed = new LinkedHashMap<>();

  /** What C would display for unhonored directives the file set, after C's handler rules. */
  private final Map<String, String> unhonoredDisplay = new HashMap<>();

  private final List<Diagnostic> diagnostics = new ArrayList<>();

  /** {@link #diagnostics}' distinct entries, for {@link #report(Diagnostic)}'s check. */
  private final Set<Diagnostic> reported = new HashSet<>();

  MushConfig() {
    for (Setting setting : Setting.values()) {
      switch (setting.kind) {
        case BOOL, INT -> ints[setting.ordinal()] = Integer.parseInt(setting.cDefault);
        case STRING -> strings[setting.ordinal()] = setting.cDefault;
        case TEXT_MODE -> {
          // the field's initializer
        }
      }
    }
  }

  /** TinyMUSH's built-in defaults ({@code cf_init}), as with no config file at all. */
  public static MushConfig defaults() {
    return new MushConfig();
  }

  private boolean bool(Setting setting) {
    return ints[setting.ordinal()] != 0;
  }

  private int integer(Setting setting) {
    return ints[setting.ordinal()];
  }

  /** {@code starting_money} ({@code paystart}): a new player's pennies. Default 0. */
  public int startingMoney() {
    return integer(Setting.STARTING_MONEY);
  }

  /** {@code create_min_cost}: what {@code @create} costs at least. Default 10. */
  public int createMinCost() {
    return integer(Setting.CREATE_MIN_COST);
  }

  /** {@code create_max_cost}: what {@code @create} costs at most. Default 505. */
  public int createMaxCost() {
    return integer(Setting.CREATE_MAX_COST);
  }

  /** {@code sacrifice_factor}: {@code OBJECT_ENDOWMENT}'s divisor. Default 5. */
  public int sacrificeFactor() {
    return integer(Setting.SACRIFICE_FACTOR);
  }

  /** {@code sacrifice_adjust}: {@code OBJECT_ENDOWMENT}'s addend. Default -1. */
  public int sacrificeAdjust() {
    return integer(Setting.SACRIFICE_ADJUST);
  }

  /** {@code link_cost}: what linking costs. Default 1. */
  public int linkCost() {
    return integer(Setting.LINK_COST);
  }

  /** {@code open_cost}: what opening an exit costs (and taking over someone's). Default 1. */
  public int openCost() {
    return integer(Setting.OPEN_COST);
  }

  /**
   * {@code instant_recycle}: {@code @destroy} of a DESTROY_OK thing (or one whose owner is) is
   * instant. Default on.
   */
  public boolean instantRecycle() {
    return bool(Setting.INSTANT_RECYCLE);
  }

  /**
   * {@code unowned_safe} ({@code safe_unowned}): what you don't own counts as SAFE. Default off.
   */
  public boolean unownedSafe() {
    return bool(Setting.UNOWNED_SAFE);
  }

  /** {@code check_interval}: seconds between automatic {@code @dbck}s. Default 600. */
  /**
   * {@code signal_action}: what an unexpected failure does (C: a fatal signal). {@code default}
   * (false): back to the last checkpoint, keeping the relay's sessions, as C's restart with the
   * previous database; {@code exit} (true): only exit, everyone disconnected.
   */
  public boolean signalActionExit() {
    return signalActionExit;
  }

  /** {@code dump_interval}: seconds between checkpoint dumps. Default 3600. */
  public int dumpInterval() {
    return integer(Setting.DUMP_INTERVAL);
  }

  /** {@code dump_offset}: seconds from startup to the first checkpoint (0: one interval). */
  public int dumpOffset() {
    return integer(Setting.DUMP_OFFSET);
  }

  /** {@code dump_message}: broadcast before a dump (empty: nothing). */
  public String dumpMessage() {
    return strings[Setting.DUMP_MESSAGE.ordinal()];
  }

  /** {@code postdump_message}: broadcast after a dump (empty: nothing). */
  public String postdumpMessage() {
    return strings[Setting.POSTDUMP_MESSAGE.ordinal()];
  }

  /** jmush's {@code snapshot_database}: the dump file, relative to the game directory. */
  public String snapshotDatabase() {
    return strings[Setting.SNAPSHOT_DATABASE.ordinal()];
  }

  /** jmush's {@code relay_listen}: where the relay connects; empty without one. */
  public String relayListen() {
    return strings[Setting.RELAY_LISTEN.ordinal()];
  }

  /** jmush's {@code http_listen}: where the server answers HTTP; empty without it. */
  public String httpListen() {
    return strings[Setting.HTTP_LISTEN.ordinal()];
  }

  /** jmush's {@code relay_secret_file}, relative to the game directory. */
  public String relaySecretFile() {
    return strings[Setting.RELAY_SECRET_FILE.ordinal()];
  }

  public int checkInterval() {
    return integer(Setting.CHECK_INTERVAL);
  }

  /**
   * {@code check_offset}: seconds from startup to the first automatic {@code @dbck} (0: the
   * interval). Default 300.
   */
  public int checkOffset() {
    return integer(Setting.CHECK_OFFSET);
  }

  /** {@code dig_cost}: what digging a room costs (and is refunded on destroying it). Default 10. */
  public int digCost() {
    return integer(Setting.DIG_COST);
  }

  /** {@code clone_copies_cost}: {@code @clone} charges the original's value, not the minimum. */
  public boolean cloneCopiesCost() {
    return bool(Setting.CLONE_COPIES_COST);
  }

  /** {@code robot_cost}: what a robot costs (and is refunded on destroying it). Default 1000. */
  public int robotCost() {
    return integer(Setting.ROBOT_COST);
  }

  /** {@code quotas}: building quotas are enforced. Default off. */
  public boolean quotas() {
    return bool(Setting.QUOTAS);
  }

  /** {@code typed_quotas}: quotas are also enforced per object type. Default off. */
  public boolean typedQuotas() {
    return bool(Setting.TYPED_QUOTAS);
  }

  /** {@code room_quota}: quota a room uses. Default 1. */
  public int roomQuota() {
    return integer(Setting.ROOM_QUOTA);
  }

  /** {@code exit_quota}: quota an exit uses. Default 1. */
  public int exitQuota() {
    return integer(Setting.EXIT_QUOTA);
  }

  /** {@code thing_quota}: quota a thing uses. Default 1. */
  public int thingQuota() {
    return integer(Setting.THING_QUOTA);
  }

  /** {@code player_quota}: quota a player (or robot) uses. Default 1. */
  public int playerQuota() {
    return integer(Setting.PLAYER_QUOTA);
  }

  /** {@code starting_quota} ({@code start_quota}): a new player's total quota. Default 20. */
  public int startingQuota() {
    return integer(Setting.STARTING_QUOTA);
  }

  /** {@code starting_room_quota}: a new player's room quota. Default 20. */
  public int startingRoomQuota() {
    return integer(Setting.STARTING_ROOM_QUOTA);
  }

  /** {@code starting_exit_quota}: a new player's exit quota. Default 20. */
  public int startingExitQuota() {
    return integer(Setting.STARTING_EXIT_QUOTA);
  }

  /** {@code starting_thing_quota}: a new player's thing quota. Default 20. */
  public int startingThingQuota() {
    return integer(Setting.STARTING_THING_QUOTA);
  }

  /** {@code starting_player_quota}: a new player's player (robot) quota. Default 20. */
  public int startingPlayerQuota() {
    return integer(Setting.STARTING_PLAYER_QUOTA);
  }

  /** {@code earn_limit} ({@code paylimit}): no one is given more money than this. 10000. */
  public int earnLimit() {
    return integer(Setting.EARN_LIMIT);
  }

  /** {@code money_name_plural} ({@code many_coins}). Default {@code pennies}. */
  public String moneyNamePlural() {
    return strings[Setting.MONEY_NAME_PLURAL.ordinal()];
  }

  /** {@code money_name_singular} ({@code one_coin}). Default {@code penny}. */
  public String moneyNameSingular() {
    return strings[Setting.MONEY_NAME_SINGULAR.ordinal()];
  }

  /** {@code building_limit}: the database grows to fewer objects than this. Default 50000. */
  public int buildingLimit() {
    return integer(Setting.BUILDING_LIMIT);
  }

  /** {@code autozone}: new objects get their creator's zone. Default on. */
  public boolean autozone() {
    return bool(Setting.AUTOZONE);
  }

  /** {@code default_home}: the home of last resort; NOTHING (-1), the starting home. */
  public int defaultHome() {
    return integer(Setting.DEFAULT_HOME);
  }

  /** {@code wizard_obeys_linklock}: LinkLocks bind who may link anywhere too. Default off. */
  public boolean wizardObeysLinklock() {
    return bool(Setting.WIZARD_OBEYS_LINKLOCK);
  }

  /** {@code quiet_look}: {@code look} doesn't list the attributes one may read. Default on. */
  public boolean quietLook() {
    return bool(Setting.QUIET_LOOK);
  }

  /** {@code look_obey_terse} ({@code terse_look}): TERSE trims {@code look} too. Default on. */
  public boolean lookObeyTerse() {
    return bool(Setting.LOOK_OBEY_TERSE);
  }

  /** {@code terse_shows_contents}: a TERSE looker still sees contents lists. Default on. */
  public boolean terseShowsContents() {
    return bool(Setting.TERSE_SHOWS_CONTENTS);
  }

  /** {@code terse_shows_exits}: a TERSE looker still sees exit lists. Default on. */
  public boolean terseShowsExits() {
    return bool(Setting.TERSE_SHOWS_EXITS);
  }

  /** {@code terse_shows_move_messages}: a TERSE mover still gets its messages. Default on. */
  public boolean terseShowsMoveMessages() {
    return bool(Setting.TERSE_SHOWS_MOVE_MESSAGES);
  }

  /** {@code format_contents}: a location's {@code ConFormat} replaces its contents list. On. */
  public boolean formatContents() {
    return bool(Setting.FORMAT_CONTENTS);
  }

  /** {@code format_exits}: a location's {@code ExitFormat} replaces its exit list. On. */
  public boolean formatExits() {
    return bool(Setting.FORMAT_EXITS);
  }

  /** {@code dark_actions}: unseen movement still runs the action attributes. Default off. */
  public boolean darkActions() {
    return bool(Setting.DARK_ACTIONS);
  }

  /** {@code fixed_home_message}: what a FIXED player going home is told. Default empty. */
  public String fixedHomeMessage() {
    return strings[Setting.FIXED_HOME_MESSAGE.ordinal()];
  }

  /** {@code fixed_tel_message}: what a FIXED player teleporting is told. Default empty. */
  public String fixedTelMessage() {
    return strings[Setting.FIXED_TEL_MESSAGE.ordinal()];
  }

  /** {@code fascist_teleport}: teleporting out needs control of (or JUMP_OK) the room. Off. */
  public boolean fascistTeleport() {
    return bool(Setting.FASCIST_TELEPORT);
  }

  /** {@code move_match_more}: {@code goto} also finds parent, master and zone exits. Off. */
  public boolean moveMatchMore() {
    return bool(Setting.MOVE_MATCH_MORE);
  }

  /** {@code master_room}: the room whose exits are global; NOTHING (-1) for none. */
  public int masterRoom() {
    return integer(Setting.MASTER_ROOM);
  }

  /** Production's {@code comsys_bug} ({@code COMSYS_BUG}): the comsys hook object, -1 for none. */
  public int comsysBug() {
    return integer(Setting.COMSYS_BUG);
  }

  /**
   * Production's {@code newbie_channel} ({@code NEWBIE_CHANNEL}): the channel new players join
   * besides the public one, empty for none.
   */
  public String newbieChannel() {
    return strings[Setting.NEWBIE_CHANNEL.ordinal()];
  }

  /** Production's {@code newbie_calias}: new players' alias for {@link #newbieChannel}. */
  public String newbieAlias() {
    return strings[Setting.NEWBIE_CALIAS.ordinal()];
  }

  /** jmush's {@code movehook_before} (production's {@code MOVEHOOK}): the before-hook object. */
  public int movehookBefore() {
    return integer(Setting.MOVEHOOK_BEFORE);
  }

  /** jmush's {@code movehook_after} (production's {@code MOVEHOOK}): the after-hook object. */
  public int movehookAfter() {
    return integer(Setting.MOVEHOOK_AFTER);
  }

  /** {@code wait_cost}: what queueing a command deposits (refunded when it runs). Default 10. */
  public int waitCost() {
    return integer(Setting.WAIT_COST);
  }

  /** {@code machine_command_cost}: one queued command in this many costs a penny more. 64. */
  public int machineCommandCost() {
    return integer(Setting.MACHINE_COMMAND_COST);
  }

  /** {@code player_queue_limit} ({@code queuemax}): queued entries per player. Default 100. */
  public int playerQueueLimit() {
    return integer(Setting.PLAYER_QUEUE_LIMIT);
  }

  /** {@code queue_idle_chunk}: queue entries run when no input arrived. Default 10. */
  public int queueIdleChunk() {
    return integer(Setting.QUEUE_IDLE_CHUNK);
  }

  /** {@code queue_active_chunk}: queue entries run after input. Default 10. */
  public int queueActiveChunk() {
    return integer(Setting.QUEUE_ACTIVE_CHUNK);
  }

  /**
   * jmush's {@code isolated_registers}: typed commands don't share {@code %q} registers. Off by
   * default, as in C.
   */
  public boolean isolatedRegisters() {
    return bool(Setting.ISOLATED_REGISTERS);
  }

  /** {@code read_remote_name}: names are public, even to players not nearby. Default off. */
  public boolean readRemoteName() {
    return bool(Setting.READ_REMOTE_NAME);
  }

  /** {@code read_remote_desc}: {@code Desc} is public, even to players not nearby. Default off. */
  public boolean readRemoteDesc() {
    return bool(Setting.READ_REMOTE_DESC);
  }

  /** {@code switch_default_all}: {@code @switch} runs every matching case, not the first. On. */
  public boolean switchDefaultAll() {
    return bool(Setting.SWITCH_DEFAULT_ALL);
  }

  /**
   * {@code addcommands_match_blindly}: an {@code @addcommand} none of whose patterns matched stays
   * silent (off: {@code Huh?}). Default on.
   */
  public boolean addcommandsMatchBlindly() {
    return bool(Setting.ADDCOMMANDS_MATCH_BLINDLY);
  }

  /**
   * {@code addcommands_obey_stop}: an {@code @addcommand}'s match on a STOP object ends its search.
   * Default off.
   */
  public boolean addcommandsObeyStop() {
    return bool(Setting.ADDCOMMANDS_OBEY_STOP);
  }

  /** {@code addcommands_obey_uselocks}: an {@code @addcommand} checks UseLocks. Default off. */
  public boolean addcommandsObeyUselocks() {
    return bool(Setting.ADDCOMMANDS_OBEY_USELOCKS);
  }

  /** {@code public_flags}: flag information is public. Default on. */
  public boolean publicFlags() {
    return bool(Setting.PUBLIC_FLAGS);
  }

  /**
   * {@code lattr_default_oldstyle}: an unmatched {@code lattr()} is {@code ""}, not {@code #-1 NO
   * MATCH}.
   */
  public boolean lattrOldstyle() {
    return bool(Setting.LATTR_DEFAULT_OLDSTYLE);
  }

  /** {@code function_invocation_limit}: function calls per command. Default 2500. */
  public int functionInvocationLimit() {
    return integer(Setting.FUNCTION_INVOCATION_LIMIT);
  }

  /** {@code function_recursion_limit}: function-body nesting depth. Default 50. */
  public int functionRecursionLimit() {
    return integer(Setting.FUNCTION_RECURSION_LIMIT);
  }

  /**
   * {@code output_limit} ({@code mudconf.output_limit}): the most bytes of output queued for one
   * connection -- in jmush, for one notification target during a command. Default 16384.
   */
  public int outputLimit() {
    return integer(Setting.OUTPUT_LIMIT);
  }

  /**
   * {@code stack_limit} ({@code mudconf.stack_lim}): the most items an object stack may hold --
   * checked against C's drifting per-object count, see {@code TransientState}. Default 50.
   */
  public int stackLimit() {
    return integer(Setting.STACK_LIMIT);
  }

  /**
   * {@code variables_limit} ({@code mudconf.numvars_lim}): the most x-variables an object may have.
   * Default 50.
   */
  public int variablesLimit() {
    return integer(Setting.VARIABLES_LIMIT);
  }

  /**
   * {@code structure_limit} ({@code mudconf.struct_lim}): structures an object may define -- C
   * refuses only once the count <em>exceeds</em> it, so one more fits. Default 100.
   */
  public int structureLimit() {
    return integer(Setting.STRUCTURE_LIMIT);
  }

  /**
   * {@code instance_limit} ({@code mudconf.instance_lim}): structure instances an object may have,
   * also one more than it says. Default 100.
   */
  public int instanceLimit() {
    return integer(Setting.INSTANCE_LIMIT);
  }

  /** {@code parent_recursion_limit}: {@code @parent} levels walked. Default 10. */
  public int parentRecursionLimit() {
    return integer(Setting.PARENT_RECURSION_LIMIT);
  }

  /**
   * {@code notify_recursion_limit} (C's {@code ntfy_nest_lim}): besides notification nesting, how
   * many locations {@code room()}/{@code rloc()}/{@code where_room} follow outward. Default 20.
   */
  public int notifyRecursionLimit() {
    return integer(Setting.NOTIFY_RECURSION_LIMIT);
  }

  /** {@code have_zones}: zones (and control through them) exist at all. Default on. */
  public boolean haveZones() {
    return bool(Setting.HAVE_ZONES);
  }

  /**
   * {@code search_cost}: what {@code @search}, {@code @find}, {@code @stats}, {@code @entrances},
   * {@code search()} and {@code stats()} cost.
   */
  public int searchCost() {
    return integer(Setting.SEARCH_COST);
  }

  /** {@code page_cost}: what a page costs (guests page free). Default 10. */
  public int pageCost() {
    return integer(Setting.PAGE_COST);
  }

  /** {@code page_requires_equals}: {@code page} without {@code =} is refused, not a repage. */
  public boolean pageRequiresEquals() {
    return bool(Setting.PAGE_REQUIRES_EQUALS);
  }

  /** {@code kill_min_cost}: the least a {@code kill} costs. Default 10. */
  public int killMinCost() {
    return integer(Setting.KILL_MIN_COST);
  }

  /** {@code kill_max_cost}: the most a {@code kill} costs. Default 100. */
  public int killMaxCost() {
    return integer(Setting.KILL_MAX_COST);
  }

  /**
   * {@code kill_guarantee_cost}: a {@code kill} paying this much always succeeds; one paying less
   * succeeds with chance cost/this (0: never). Default 100.
   */
  public int killGuaranteeCost() {
    return integer(Setting.KILL_GUARANTEE_COST);
  }

  /** {@code events_daily_hour}: the hour {@code @daily} attributes run at. Default 7. */
  public int eventsDailyHour() {
    return integer(Setting.EVENTS_DAILY_HOUR);
  }

  /**
   * {@code booleans_oldstyle}: for the {@code xlate()} functions only {@code #0}, {@code #-1} and
   * {@code #} text that isn't a dbref are false, as in 2.x. Default off.
   */
  public boolean booleansOldstyle() {
    return bool(Setting.BOOLEANS_OLDSTYLE);
  }

  /** {@code exit_calls_move}: typing an exit's name runs the {@code goto} command. Off. */
  public boolean exitCallsMove() {
    return bool(Setting.EXIT_CALLS_MOVE);
  }

  /** {@code find_money_chance}: one move in this many finds a penny; 0 (the default): none. */
  public int findMoneyChance() {
    return integer(Setting.FIND_MONEY_CHANCE);
  }

  /** {@code indent_desc}: a room's own description gets a blank line before and after. Off. */
  public boolean indentDesc() {
    return bool(Setting.INDENT_DESC);
  }

  /** {@code objeval_requires_control}: {@code objeval()} needs control of its object. Off. */
  public boolean objevalRequiresControl() {
    return bool(Setting.OBJEVAL_REQUIRES_CONTROL);
  }

  /** {@code safer_passwords}: new passwords need mixed case and a digit or symbol. Off. */
  public boolean saferPasswords() {
    return bool(Setting.SAFER_PASSWORDS);
  }

  /** {@code idle_timeout}: seconds of silence that end a connection. Default 3600. */
  public int idleTimeout() {
    return integer(Setting.IDLE_TIMEOUT);
  }

  /** {@code conn_timeout}: seconds a connection may take to log in. Default 120. */
  public int connTimeout() {
    return integer(Setting.CONN_TIMEOUT);
  }

  /** {@code idle_interval}: seconds between idle checks. Default 60. */
  public int idleInterval() {
    return integer(Setting.IDLE_INTERVAL);
  }

  /** {@code idle_wiz_dark}: players who may idle go DARK instead of being timed out. Off. */
  public boolean idleWizDark() {
    return bool(Setting.IDLE_WIZ_DARK);
  }

  /** {@code sweep_dark}: {@code @sweep} works in DARK locations. */
  public boolean sweepDark() {
    return bool(Setting.SWEEP_DARK);
  }

  /** {@code trace_topdown}: TRACE output comes outermost scan first, after the whole evaluation. */
  public boolean traceTopdown() {
    return bool(Setting.TRACE_TOPDOWN);
  }

  /** {@code trace_output_limit}: the most TRACE lines one evaluation shows. */
  public int traceOutputLimit() {
    return integer(Setting.TRACE_OUTPUT_LIMIT);
  }

  /** {@code examine_flags}: {@code examine} lists the flags by name. */
  public boolean examineFlags() {
    return bool(Setting.EXAMINE_FLAGS);
  }

  /**
   * {@code use_global_aconn}: the master room's and its contents' {@code @aconnect}/{@code
   * @adisconnect} run too. Default on.
   */
  public boolean useGlobalAconn() {
    return bool(Setting.USE_GLOBAL_ACONN);
  }

  /**
   * {@code global_aconn_uselocks}: those of the master room's contents obey USE locks. Default off.
   */
  public boolean globalAconnUselocks() {
    return bool(Setting.GLOBAL_ACONN_USELOCKS);
  }

  /**
   * {@code require_cmds_flag}: only COMMANDS-flagged objects are searched for $-commands. Default
   * on.
   */
  public boolean requireCmdsFlag() {
    return bool(Setting.REQUIRE_CMDS_FLAG);
  }

  /** {@code match_own_commands}: non-players match $-commands on themselves. Default off. */
  public boolean matchOwnCommands() {
    return bool(Setting.MATCH_OWN_COMMANDS);
  }

  /** {@code player_match_own_commands}: so do players (with match_own_commands). Default off. */
  public boolean playerMatchOwnCommands() {
    return bool(Setting.PLAYER_MATCH_OWN_COMMANDS);
  }

  /**
   * {@code local_master_rooms}: ZONE parent rooms' contents act as local master rooms. Default on.
   */
  public boolean localMasterRooms() {
    return bool(Setting.LOCAL_MASTER_ROOMS);
  }

  /** {@code zone_recursion_limit}: how far up a zone chain control is looked for. Default 20. */
  public int zoneRecursionLimit() {
    return integer(Setting.ZONE_RECURSION_LIMIT);
  }

  /** {@code mud_name}: the game's name ({@code mudname()}). Default {@code TinyMUSH}. */
  public String mudName() {
    return strings[Setting.MUD_NAME.ordinal()];
  }

  /**
   * {@code space_compress}: command lines and evaluated text squeeze runs of spaces. Default on.
   */
  public boolean spaceCompress() {
    return bool(Setting.SPACE_COMPRESS);
  }

  /** {@code player_listen}: players' {@code @listen} and {@code ^}-patterns count. Default off. */
  public boolean playerListen() {
    return bool(Setting.PLAYER_LISTEN);
  }

  /** {@code pemit_any_object}: {@code @pemit} reaches objects anywhere. Default off. */
  public boolean pemitAnyObject() {
    return bool(Setting.PEMIT_ANY_OBJECT);
  }

  /** {@code robot_speech}: robots may speak where their owners don't control. Default on. */
  public boolean robotSpeech() {
    return bool(Setting.ROBOT_SPEECH);
  }

  /** {@code port}: the port players connect to. Default 6250. */
  public int port() {
    return integer(Setting.PORT);
  }

  /** {@code timeslice}: milliseconds per command-quota refill. Default 1000. */
  public int timeslice() {
    return integer(Setting.TIMESLICE);
  }

  /** {@code command_quota_max}: the most commands a connection banks up. Default 100. */
  public int commandQuotaMax() {
    return integer(Setting.COMMAND_QUOTA_MAX);
  }

  /** {@code command_quota_increment}: commands a connection gains per timeslice. Default 1. */
  public int commandQuotaIncrement() {
    return integer(Setting.COMMAND_QUOTA_INCREMENT);
  }

  /** {@code retry_limit}: failed connects before the connection is dropped. Default 3. */
  public int retryLimit() {
    return integer(Setting.RETRY_LIMIT);
  }

  /** {@code max_players}: the most connected players; {@code -1}, no limit. Default -1. */
  public int maxPlayers() {
    return integer(Setting.MAX_PLAYERS);
  }

  /** {@code site_chars}: how much of a site WHO shows wizards; 0, all of it. Default 25. */
  public int siteChars() {
    return integer(Setting.SITE_CHARS);
  }

  /** {@code player_starting_room}: where new players start. Default #0. */
  public int playerStartingRoom() {
    return integer(Setting.PLAYER_STARTING_ROOM);
  }

  /** {@code player_starting_home}: new players' home; NOTHING (-1), the starting room. */
  public int playerStartingHome() {
    return integer(Setting.PLAYER_STARTING_HOME);
  }

  /** {@code player_name_spaces}: player names may contain spaces. Default on. */
  public boolean playerNameSpaces() {
    return bool(Setting.PLAYER_NAME_SPACES);
  }

  /** {@code connect_file}: the connect screen, relative to the game directory. */
  public String connectFile() {
    return strings[Setting.CONNECT_FILE.ordinal()];
  }

  /** {@code motd_file}: shown to a player on connecting. */
  public String motdFile() {
    return strings[Setting.MOTD_FILE.ordinal()];
  }

  /** {@code wizard_motd_file}: shown to a wizard on connecting, after the MOTD. */
  public String wizardMotdFile() {
    return strings[Setting.WIZARD_MOTD_FILE.ordinal()];
  }

  /** {@code newuser_file}: shown to a newly created player. */
  public String newuserFile() {
    return strings[Setting.NEWUSER_FILE.ordinal()];
  }

  /** {@code quit_file}: shown on QUIT. */
  public String quitFile() {
    return strings[Setting.QUIT_FILE.ordinal()];
  }

  /** {@code GBUF_SIZE - 1}: how much of a message {@code @motd} keeps ({@code strncpy}). */
  private static final int MOTD_MAX = 1023;

  /**
   * {@code @motd}: replaces one of the four messages at runtime -- {@code motd_message}, {@code
   * wizard_motd_message}, {@code down_motd_message} or {@code full_motd_message} -- cut to C's
   * buffer.
   */
  public void setMotd(MotdKind kind, String message) {
    Setting setting =
        switch (kind) {
          case CONNECT -> Setting.MOTD_MESSAGE;
          case WIZARD -> Setting.WIZARD_MOTD_MESSAGE;
          case DOWN -> Setting.DOWN_MOTD_MESSAGE;
          case FULL -> Setting.FULL_MOTD_MESSAGE;
        };
    strings[setting.ordinal()] =
        message.length() > MOTD_MAX ? message.substring(0, MOTD_MAX) : message;
  }

  /** The messages {@link #setMotd} replaces. */
  public enum MotdKind {
    CONNECT,
    WIZARD,
    DOWN,
    FULL
  }

  /** {@code down_file}: shown to a login refused while logins are disabled. */
  public String downFile() {
    return strings[Setting.DOWN_FILE.ordinal()];
  }

  /** {@code full_file}: shown to a login refused because the game is full. */
  public String fullFile() {
    return strings[Setting.FULL_FILE.ordinal()];
  }

  /** {@code down_motd_message}: the line after {@code down_file}. Default empty. */
  public String downMotdMessage() {
    return strings[Setting.DOWN_MOTD_MESSAGE.ordinal()];
  }

  /** {@code full_motd_message}: the line after {@code full_file}. Default empty. */
  public String fullMotdMessage() {
    return strings[Setting.FULL_MOTD_MESSAGE.ordinal()];
  }

  /**
   * {@code badsite_file}: shown to a connection from a forbidden site, or a guest from a guest
   * site.
   */
  public String badsiteFile() {
    return strings[Setting.BADSITE_FILE.ordinal()];
  }

  /** {@code connect_reg_file}: the connect screen of a registration site. */
  public String connectRegFile() {
    return strings[Setting.CONNECT_REG_FILE.ordinal()];
  }

  /** {@code register_create_file}: what {@code create} shows on a registration site. */
  public String registerCreateFile() {
    return strings[Setting.REGISTER_CREATE_FILE.ordinal()];
  }

  /** {@code guest_file}: what a guest sees on connecting, instead of the MOTD. */
  public String guestFile() {
    return strings[Setting.GUEST_FILE.ordinal()];
  }

  /** {@code guest_char_num}: the prototype guest; NOTHING (-1, the default): no guests. */
  public int guestCharNum() {
    return integer(Setting.GUEST_CHAR_NUM);
  }

  /**
   * {@code guest_nuker}: the wizard who creates and destroys guests (C uses #1 if it isn't one).
   */
  public int guestNuker() {
    return integer(Setting.GUEST_NUKER);
  }

  /** {@code number_guests}: how many guests (named {@code <prefix>1} ...) may exist. Default 30. */
  public int numberGuests() {
    return integer(Setting.NUMBER_GUESTS);
  }

  /** {@code guest_prefix}: guests' names and password; connecting as a prefix of it makes one. */
  public String guestPrefix() {
    return strings[Setting.GUEST_PREFIX.ordinal()];
  }

  /** {@code guest_starting_room}: where guests start; NOTHING: {@code player_starting_room}. */
  public int guestStartingRoom() {
    return integer(Setting.GUEST_STARTING_ROOM);
  }

  /**
   * The access list ({@code mudstate.access_list}: {@code forbid_site}, {@code register_site},
   * {@code guest_site}, {@code permit_site}), in config order -- the first rule matching a site
   * decides.
   */
  public List<SiteRule> accessSites() {
    return Collections.unmodifiableList(accessSites);
  }

  /** The suspect list ({@code suspect_site}, {@code trust_site}), in config order. */
  public List<SiteRule> suspectSites() {
    return Collections.unmodifiableList(suspectSites);
  }

  /** {@code site_check} over both lists: a site's {@code H_*} bits. */
  public int hostInfo(java.net.InetAddress address) {
    return SiteRule.check(accessSites, address) | SiteRule.check(suspectSites, address);
  }

  /** {@code html_connect_file}: the connect screen a Pueblo client gets. */
  public String htmlConnectFile() {
    return strings[Setting.HTML_CONNECT_FILE.ordinal()];
  }

  /** {@code pueblo_message}: what answers {@code PUEBLOCLIENT}, switching the client to HTML. */
  public String puebloMessage() {
    return strings[Setting.PUEBLO_MESSAGE.ordinal()];
  }

  /** {@code motd_message}: the one-line MOTD shown on connecting. Default empty. */
  public String motdMessage() {
    return strings[Setting.MOTD_MESSAGE.ordinal()];
  }

  /** {@code wizard_motd_message}: the one-line wizard MOTD. Default empty. */
  public String wizardMotdMessage() {
    return strings[Setting.WIZARD_MOTD_MESSAGE.ordinal()];
  }

  /** {@code pemit_far_players}: @pemit reaches players anywhere, after a page check. */
  public boolean pemitFarPlayers() {
    return bool(Setting.PEMIT_FAR_PLAYERS);
  }

  /** {@code quiet_whisper}: the room isn't told who whispered to whom. Default on. */
  public boolean quietWhisper() {
    return bool(Setting.QUIET_WHISPER);
  }

  /** {@code dark_sleepers}: disconnected players can't be seen. Default on. */
  public boolean darkSleepers() {
    return bool(Setting.DARK_SLEEPERS);
  }

  /** {@code see_owned_dark}: you see your own DARK objects. Default on. */
  public boolean seeOwnedDark() {
    return bool(Setting.SEE_OWNED_DARK);
  }

  /** {@code lock_recursion_limit}: how deep {@code @obj} lock indirection may nest. Default 20. */
  public int lockRecursionLimit() {
    return integer(Setting.LOCK_RECURSION_LIMIT);
  }

  /**
   * {@code no_ambiguous_match}: an ambiguous object match resolves to one of the candidates instead
   * of failing ("I don't know which one you mean!"). C picks randomly; jmush the last candidate.
   * Default off.
   */
  public boolean noAmbiguousMatch() {
    return bool(Setting.NO_AMBIGUOUS_MATCH);
  }

  /**
   * {@code ansi_colors}: {@code %x} and {@code ansi()} emit color codes, and players without the
   * {@code ANSI} flag get them stripped on delivery. Off, both emit no codes at all. Default on.
   */
  public boolean ansiColors() {
    return bool(Setting.ANSI_COLORS);
  }

  /**
   * {@code fix_ansi} (jmush only; production's {@code FIX_ANSI} patch, an assumed mapping -- see
   * DESIGN.md's production patches): {@code ansi()} follows every reset in its text with its own
   * codes again. Default off, as vanilla TinyMUSH.
   */
  public boolean fixAnsi() {
    return patchEnabled(ProductionPatch.FIX_ANSI);
  }

  /**
   * Whether a production patch's switch ({@link ProductionPatch#directive}, jmush only) is on.
   * Default off, as vanilla TinyMUSH.
   */
  public boolean patchEnabled(ProductionPatch patch) {
    if (patch == ProductionPatch.COMSYS_BUG) {
      return comsysBug() >= 0;
    }
    if (patch == ProductionPatch.NEWBIE_CHANNEL) {
      return !newbieChannel().isEmpty();
    }
    return patches.contains(patch);
  }

  /**
   * {@code text_mode} (jmush only): how text behaves -- see {@link TextMode}. Default {@link
   * TextMode#COMPATIBLE}.
   */
  public TextMode textMode() {
    return textMode;
  }

  /**
   * A directive's value as {@code config()} shows it ({@code cf_display}): an {@code int}, {@code
   * bool} or {@code const} directive as a number (booleans {@code 1}/{@code 0}), a {@code string}
   * one as text. {@code null} for a name C doesn't know; a {@link ConfigValue} without a value for
   * one of another kind (C answers those with a permission error). The value is jmush's own where
   * it honors the directive, else what the file set (read by C's handler rules), else C's default.
   */
  public ConfigValue display(String name) {
    String key = CLocale.toLower(name);
    ConfigDirective directive = ConfigDirectives.byName(key).orElse(null);
    if (directive == null) {
      return displayJmushOnly(key);
    }
    boolean numeric = directive.handler().numeric();
    if (!numeric && directive.handler() != ConfigDirective.Handler.STRING) {
      return new ConfigValue(directive, null);
    }
    Setting setting = Setting.BY_NAME.get(directive.name());
    String value;
    if (SUBSYSTEM_SWITCHES.contains(directive.name()) && !claimed.containsKey(directive.name())) {
      // the subsystem is a module that isn't enabled: the server doesn't have it
      value = "0";
    } else if (setting != null) {
      value =
          setting.kind == Kind.STRING
              ? strings[setting.ordinal()]
              : Integer.toString(integer(setting));
    } else {
      value = unhonoredDisplay.get(directive.name());
      if (value == null) {
        value = defaultDisplay(directive, numeric);
      }
    }
    return new ConfigValue(directive, value);
  }

  /**
   * A jmush-only directive for {@code config()}, readable by everyone: the production-patch
   * switches (e.g. {@code fix_ansi}, shown as C shows a {@code cf_bool}, 0 or 1), so softcode can
   * tell which behaviour a server runs. {@code null} (no such directive) for the others, i.e.
   * {@code text_mode}, which no C build has.
   */
  private ConfigValue displayJmushOnly(String name) {
    ProductionPatch patch = ProductionPatch.byDirective(name);
    if (patch != null) {
      ConfigDirective directive =
          ConfigDirective.builder()
              .name(patch.directive())
              .handler(ConfigDirective.Handler.BOOL)
              .cDefault("0")
              .description(patch.description())
              .readAccess("CA_PUBLIC")
              .build();
      return new ConfigValue(directive, patchEnabled(patch) ? "1" : "0");
    }
    // production's own patch directives, which its config() shows (production-verified: the newbie
    // ones as a mortal, the others as a wizard; guess: those are readable by everyone too)
    Setting setting =
        switch (name) {
          case "comsys_bug" -> Setting.COMSYS_BUG;
          case "movehook_before" -> Setting.MOVEHOOK_BEFORE;
          case "movehook_after" -> Setting.MOVEHOOK_AFTER;
          case "newbie_channel" -> Setting.NEWBIE_CHANNEL;
          case "newbie_calias" -> Setting.NEWBIE_CALIAS;
          default -> null;
        };
    if (setting != null) {
      boolean text = setting.kind == Kind.STRING;
      ConfigDirective directive =
          ConfigDirective.builder()
              .name(name)
              .handler(text ? ConfigDirective.Handler.STRING : ConfigDirective.Handler.INT)
              .cDefault(setting.cDefault)
              .description(setting.jmushDescription)
              .readAccess("CA_PUBLIC")
              .build();
      return new ConfigValue(
          directive, text ? strings[setting.ordinal()] : Integer.toString(integer(setting)));
    }
    return null;
  }

  /** C's default as {@code cf_display} shows it: the catalog's {@code cf_init} literal. */
  private static String defaultDisplay(ConfigDirective directive, boolean numeric) {
    String text = directive.cDefault();
    if (!numeric) {
      return text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")
          ? text.substring(1, text.length() - 1)
          : text;
    }
    // the few symbolic defaults: NOTHING, and udb_defs.h's cache sizes
    return switch (text) {
      case "NOTHING" -> "-1";
      case "CACHE_DEPTH" -> "10";
      case "CACHE_WIDTH" -> "20";
      default -> Integer.toString(CNumbers.atoi(text));
    };
  }

  /**
   * {@code flag_alias}: lowercase alias to the flag name it was given for (as written, lowercased).
   */
  public Map<String, String> flagAliases() {
    return Collections.unmodifiableMap(flagAliases);
  }

  /** {@code attr_alias}: uppercase alias to the built-in attribute name it was given for. */
  public Map<String, String> attributeAliases() {
    return Collections.unmodifiableMap(attributeAliases);
  }

  /** {@code function_alias}: lowercase alias to the function name it was given for. */
  public Map<String, String> functionAliases() {
    return Collections.unmodifiableMap(functionAliases);
  }

  /**
   * {@code alias}: command alias to the command (maybe with {@code /switch}) it was given for, both
   * as written -- C doesn't lowercase them, and since typed commands are lowercased before lookup,
   * an alias with an uppercase letter is never reached. First definition wins.
   */
  public Map<String, String> commandAliases() {
    return Collections.unmodifiableMap(commandAliases);
  }

  /**
   * An {@code access} line ({@code cf_access}): {@code <command> <bits>} or {@code
   * <command>/<switch> <bits>}, the bits names from C's {@code access_nametab}, each maybe negated
   * with {@code !}.
   */
  public record AccessLine(String value, Source source) {}

  /** The {@code access} lines, in order: each applies to the command table as it stands. */
  public List<AccessLine> commandAccess() {
    return Collections.unmodifiableList(commandAccess);
  }

  /**
   * A help-file command: {@code helpfile} or {@code raw_helpfile} ({@code add_helpfile}) -- {@code
   * command} shows topics of {@code <path>.txt} (relative to the game directory), its lines
   * evaluated unless {@code raw}. {@code source} is null for the two C's {@code main()} adds.
   */
  public record HelpFileLine(String command, String path, boolean raw, Source source) {}

  /**
   * The help files by number (C's {@code hfiletab}): {@code help} and {@code wizhelp} (both raw,
   * {@code text/help} and {@code text/wizhelp}), then the config's lines in order.
   */
  public List<HelpFileLine> helpFiles() {
    return Collections.unmodifiableList(helpFiles);
  }

  /** Where a directive (or, for aliases, {@code "flag_alias <alias>"}) was last set. */
  public Optional<Source> sourceOf(String key) {
    return Optional.ofNullable(sources.get(key));
  }

  /** The raw values of directives C knows but jmush doesn't honor yet, by name. */
  public Map<String, String> unhonoredValues() {
    return Collections.unmodifiableMap(unhonoredValues);
  }

  public List<Diagnostic> diagnostics() {
    return Collections.unmodifiableList(diagnostics);
  }

  /**
   * For consumers resolving aliases (e.g. a function alias whose target isn't ported yet). A
   * diagnostic equal to one already reported is dropped, so consumers that resolve the aliases each
   * time they are built (every {@code Database}, every {@code FunctionRegistry.forConfig}) leave
   * the list as one resolution would.
   */
  public void report(Diagnostic diagnostic) {
    if (reported.add(diagnostic)) {
      diagnostics.add(diagnostic);
    }
  }

  /**
   * The modules to enable, from the {@code module} lines (jmush's, as TinyMUSH 3.1's): names in the
   * order given, which is the order their hooks run.
   */
  public List<String> modules() {
    return List.copyOf(modules.keySet());
  }

  /** Where the {@code module} line for {@code module} was. */
  public Optional<Source> moduleSource(String module) {
    return Optional.ofNullable(modules.get(module));
  }

  /** {@code module_directory} (jmush only): where module jars are, relative to the game. */
  public String moduleDirectory() {
    return strings[Setting.MODULE_DIRECTORY.ordinal()];
  }

  /**
   * For a module: takes over directive {@code name} and returns its value. A directive in C's
   * catalog (e.g. comsys's {@code public_channel}) stops being reported as not honored, and its
   * value is read by C's handler rules -- what {@code config()} shows, C's default if the file
   * didn't set it. A directive of the module's own stops being reported as unknown; its value is
   * the file's text, else {@code defaultValue}. Directives jmush itself honors can't be claimed.
   *
   * @param defaultValue the value of a directive of the module's own if the file didn't set it
   *     (ignored for catalog directives, whose default is C's)
   * @param description what the directive does, for {@link #describe}; the catalog's own
   *     description is used for C's directives if this is empty
   * @throws IllegalArgumentException if jmush honors {@code name} itself
   */
  public String claim(String name, String defaultValue, String description) {
    String key = CLocale.toLower(name);
    if (Setting.BY_NAME.containsKey(key) || ProductionPatch.byDirective(key) != null) {
      throw new IllegalArgumentException(key + " is honored by jmush itself");
    }
    Optional<ConfigDirective> directive = ConfigDirectives.byName(key);
    claimed.put(
        key,
        description.isEmpty()
            ? directive.map(ConfigDirective::description).orElse("")
            : description);
    diagnostics.removeIf(
        d ->
            d.directive().equals(key)
                && (d.kind() == Diagnostic.Kind.NOT_HONORED
                    || d.kind() == Diagnostic.Kind.UNKNOWN_DIRECTIVE));
    reported.retainAll(diagnostics);
    if (directive.isPresent()) {
      ConfigValue shown = display(key);
      return shown.value() != null
          ? shown.value()
          : unhonoredValues.getOrDefault(key, defaultValue);
    }
    return unknownValues.getOrDefault(key, defaultValue);
  }

  /**
   * A human-readable summary of every honored setting -- value, C default, where it was set and C's
   * description -- followed by the diagnostics. For logs and debugging.
   */
  public String describe() {
    StringBuilder out = new StringBuilder();
    for (Setting setting : Setting.values()) {
      String name = setting.directive;
      ConfigDirective directive = ConfigDirectives.byName(name).orElse(null);
      out.append(name).append(" = ").append(describeValue(setting));
      if (directive != null && !directive.cDefault().isEmpty()) {
        out.append(" (default ").append(directive.cDefault()).append(')');
      }
      sourceOf(name).ifPresent(s -> out.append(" [").append(s).append(']'));
      if (directive != null && !directive.description().isEmpty()) {
        out.append(" -- ").append(directive.description());
      } else if (setting.jmushDescription != null) {
        out.append(" -- ").append(setting.jmushDescription);
      }
      out.append('\n');
    }
    for (ProductionPatch patch : ProductionPatch.values()) {
      if (!patch.switched()) {
        continue; // its own directive is in the table above
      }
      out.append(patch.directive())
          .append(" = ")
          .append(patchEnabled(patch))
          .append(" (default false)");
      sourceOf(patch.directive()).ifPresent(s -> out.append(" [").append(s).append(']'));
      out.append(" -- ").append(patch.description()).append('\n');
    }
    for (Map.Entry<String, Source> module : modules.entrySet()) {
      out.append("module ")
          .append(module.getKey())
          .append(" [")
          .append(module.getValue())
          .append("]\n");
    }
    for (Map.Entry<String, String> claim : claimed.entrySet()) {
      out.append(claim.getKey()).append(" (a module's)");
      sourceOf(claim.getKey()).ifPresent(s -> out.append(" [").append(s).append(']'));
      if (!claim.getValue().isEmpty()) {
        out.append(" -- ").append(claim.getValue());
      }
      out.append('\n');
    }
    out.append(flagAliases.size())
        .append(" flag aliases, ")
        .append(attributeAliases.size())
        .append(" attribute aliases, ")
        .append(functionAliases.size())
        .append(" function aliases, ")
        .append(commandAliases.size())
        .append(" command aliases\n");
    // directives C knows but jmush doesn't honor yet: one line per directive, with a count --
    // a real config repeats some (e.g. ~250 command "alias" lines); diagnostics() has them all
    Map<String, List<Diagnostic>> unhonored = new LinkedHashMap<>();
    for (Diagnostic diagnostic : diagnostics) {
      if (diagnostic.kind() == Diagnostic.Kind.NOT_HONORED) {
        unhonored.computeIfAbsent(diagnostic.directive(), k -> new ArrayList<>()).add(diagnostic);
      } else {
        out.append(diagnostic).append('\n');
      }
    }
    for (Map.Entry<String, List<Diagnostic>> entry : unhonored.entrySet()) {
      Diagnostic first = entry.getValue().get(0);
      out.append("NOT_HONORED ").append(entry.getKey());
      if (entry.getValue().size() > 1) {
        out.append(" x").append(entry.getValue().size()).append(" (first: ").append(first.detail());
      } else {
        out.append(" (").append(first.detail());
      }
      out.append(", ").append(first.source()).append(")\n");
    }
    return out.toString();
  }

  private String describeValue(Setting setting) {
    return switch (setting.kind) {
      case BOOL -> bool(setting) ? "true" : "false";
      case INT -> Integer.toString(integer(setting));
      case STRING -> strings[setting.ordinal()];
      case TEXT_MODE -> CLocale.toLower(textMode.name());
    };
  }

  // --- applying directives (ConfigLoader) ---

  /**
   * {@code cf_set}: applies one directive, recording its source; {@code include} is the loader's.
   */
  void set(String name, String value, Source source) {
    ProductionPatch patch = ProductionPatch.byDirective(name);
    if (patch != null) {
      if (cfBool(name, value, source) != 0) {
        patches.add(patch);
      } else {
        patches.remove(patch);
      }
      sources.put(name, source);
      return;
    }
    if (name.equals("module")) {
      addModule(CLocale.strip(value), source);
      return;
    }
    Setting setting = Setting.BY_NAME.get(name);
    if (setting != null) {
      apply(setting, value, source);
      return;
    }
    Optional<ConfigDirective> found = ConfigDirectives.byName(name);
    if (found.isEmpty()) {
      unknownValues.put(name, value);
      sources.put(name, source);
      report(Diagnostic.Kind.UNKNOWN_DIRECTIVE, name, value, source);
      return;
    }
    ConfigDirective directive = found.get();
    switch (name) {
      case "flag_alias" -> alias(flagAliases, name, value, source, false);
      case "attr_alias" -> alias(attributeAliases, name, value, source, true);
      case "function_alias" -> alias(functionAliases, name, value, source, false);
      case "alias" -> commandAlias(name, value, source);
      case "access" -> commandAccess.add(new AccessLine(value, source));
      case "attr_access",
              "attr_cmd_access",
              "flag_access",
              "function_access",
              "list_access",
              "logout_cmd_access",
              "power_access",
              "user_attr_access" ->
          tableAccess.add(new TableAccessLine(name, value, source));
      case "config_access" -> configAccess.add(new ConfigAccessLine(value, false, source));
      case "config_read_access" -> configAccess.add(new ConfigAccessLine(value, true, source));
      case "forbid_site",
              "register_site",
              "guest_site",
              "permit_site",
              "suspect_site",
              "trust_site" ->
          addSite(
              name,
              value,
              source,
              false,
              detail -> report(Diagnostic.Kind.INVALID_VALUE, name, detail, source));
      case "helpfile" -> helpFile(name, value, source, false);
      case "raw_helpfile" -> helpFile(name, value, source, true);
      case "bad_name" -> badName(value, false);
      case "good_name" -> badName(value, true);
      case "player_flags",
              "room_flags",
              "exit_flags",
              "thing_flags",
              "robot_flags",
              "stripped_flags" ->
          addLine(name, value, source);
      case "signal_action" -> {
        // cf_option
        OptionWord action = option(SIGNAL_ACTIONS, CLocale.strip(value));
        if (action == null) {
          report(Diagnostic.Kind.INVALID_VALUE, name, "Value not found: " + value, source);
          return;
        }
        signalActionExit = action.value() == 1;
        sources.put(name, source);
      }
      case "log", "log_options" ->
          setLog(
              name,
              value,
              source,
              detail -> report(Diagnostic.Kind.INVALID_VALUE, name, detail, source));
      default -> {
        unhonoredValues.put(name, value);
        report(
            Diagnostic.Kind.NOT_HONORED,
            name,
            value.isEmpty() ? directive.description() : value,
            source);
        recordUnhonoredDisplay(directive, value, source);
        sources.put(name, source);
      }
    }
  }

  /**
   * Applies an honored directive by its row's kind. Every row but jmush's own ({@code text_mode})
   * is in C's catalog, which holds the limits {@code cf_int} and {@code cf_string} check.
   */
  private void apply(Setting setting, String value, Source source) {
    String name = setting.directive;
    int i = setting.ordinal();
    switch (setting.kind) {
      case BOOL -> ints[i] = cfBool(name, value, source);
      case INT ->
          ints[i] =
              setting.jmushDescription != null
                  ? CNumbers.atoi(value) // jmush's own: no catalog limits
                  : cfInt(catalogEntry(name), value, source).orElse(ints[i]);
      case STRING ->
          strings[i] =
              setting.jmushDescription != null
                  ? value
                  : cfString(catalogEntry(name), value, source);
      case TEXT_MODE -> {
        setTextMode(name, value, source); // records its source only if accepted
        return;
      }
    }
    sources.put(name, source);
  }

  private static ConfigDirective catalogEntry(String name) {
    return ConfigDirectives.byName(name)
        .orElseThrow(() -> new IllegalStateException(name + " is not in C's catalog"));
  }

  /** What {@code config()} would show after C's handler took {@code value}. */
  private void recordUnhonoredDisplay(ConfigDirective directive, String value, Source source) {
    String name = directive.name();
    switch (directive.handler()) {
      case BOOL -> unhonoredDisplay.put(name, Integer.toString(cfBool(name, value, source)));
      case INT -> {
        OptionalInt read = cfInt(directive, value, source);
        if (read.isPresent()) {
          unhonoredDisplay.put(name, Integer.toString(read.getAsInt()));
        }
      }
      case STRING -> unhonoredDisplay.put(name, cfString(directive, value, source));
      case CONST, OTHER -> {
        // cf_const refuses any change; other kinds aren't displayed
      }
    }
  }

  void includeFailed(String file, Source source) {
    report(Diagnostic.Kind.INCLUDE_FAILED, "include", file, source);
  }

  void ignoredLine(String directive, String line, Source source) {
    report(
        Diagnostic.Kind.IGNORED_LINE,
        directive,
        "no newline at the end of the file: " + line,
        source);
  }

  /** A {@code module} line (jmush's own directive, as TinyMUSH 3.1's). */
  private void addModule(String module, Source source) {
    if (module.isEmpty() || module.indexOf(' ') >= 0) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          "module",
          module + " (ignored: one name per line)",
          source);
    } else if (modules.containsKey(module)) {
      report(Diagnostic.Kind.MODULE_PROBLEM, "module", module + " given twice (ignored)", source);
    } else {
      modules.put(module, source);
    }
  }

  /** A {@code text_mode} line (jmush's own directive). */
  private void setTextMode(String name, String value, Source source) {
    String v = CLocale.toLower(value);
    if (!v.equals("compatible")) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          name,
          v.equals("unicode")
              ? "unicode isn't implemented yet; staying compatible"
              : "expected compatible or unicode: " + value,
          source);
      return;
    }
    textMode = TextMode.COMPATIBLE;
    sources.put(name, source);
  }

  /**
   * {@code cf_bool}: {@code search_nametab} over {@code true}/{@code false}/{@code yes}/{@code
   * no}/{@code 1}/{@code 0}, accepting any non-empty case-insensitive prefix; anything else is
   * false (reported as invalid).
   */
  private int cfBool(String name, String value, Source source) {
    OptionWord word = option(BOOL_WORDS, value);
    if (word != null) {
      return word.value();
    }
    report(Diagnostic.Kind.INVALID_VALUE, name, value + " (read as false)", source);
    return 0;
  }

  /**
   * {@code cf_int}: refused if the catalog's cap ({@code limit}, when positive) is below {@code
   * atoi(value)}; else {@code sscanf("%d")} (see {@link CNumbers#scanInt}). Empty: the value stays.
   */
  private OptionalInt cfInt(ConfigDirective directive, String value, Source source) {
    int cap = directive.limit();
    if (cap > 0 && CNumbers.atoi(value) > cap) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          directive.name(),
          value + " (value exceeds limit of " + cap + "; ignored)",
          source);
      return OptionalInt.empty();
    }
    OptionalInt read = CNumbers.scanInt(value);
    if (read.isEmpty()) {
      report(Diagnostic.Kind.INVALID_VALUE, directive.name(), value + " (ignored)", source);
    }
    return read;
  }

  /** {@code cf_string}: cut to one less than the buffer size ({@code limit}), if that is set. */
  private String cfString(ConfigDirective directive, String value, Source source) {
    int size = directive.limit();
    if (size > 0 && value.length() >= size) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          directive.name(),
          value + " (string truncated to " + (size - 1) + " characters)",
          source);
      return value.substring(0, size - 1);
    }
    return value;
  }

  private void report(Diagnostic.Kind kind, String directive, String detail, Source source) {
    Diagnostic diagnostic =
        Diagnostic.builder().kind(kind).directive(directive).detail(detail).source(source).build();
    diagnostics.add(diagnostic);
    reported.add(diagnostic);
  }

  /**
   * {@code cf_alias}: {@code alias original}, split on spaces, tabs, {@code =} or {@code ,}. The
   * first definition of an alias wins (C's {@code hashadd} refuses duplicates); whether the
   * original exists is checked by the consumer.
   */
  private void alias(
      Map<String, String> table, String name, String value, Source source, boolean upper) {
    String[] parts = aliasParts(name, value, source);
    if (parts == null) {
      return;
    }
    String alias = upper ? CLocale.toUpper(parts[0]) : CLocale.toLower(parts[0]);
    String original = upper ? CLocale.toUpper(parts[1]) : CLocale.toLower(parts[1]);
    if (table.putIfAbsent(alias, original) == null) {
      sources.put(name + " " + alias, source);
    } else {
      report(Diagnostic.Kind.ALIAS_PROBLEM, name, alias + " already defined", source);
    }
  }

  /** {@code cf_site}'s directives: whether each adds to the suspect list, and with which flag. */
  private record SiteDirective(boolean suspect, int flag) {}

  private static final Map<String, SiteDirective> SITE_DIRECTIVES =
      Map.of(
          "forbid_site", new SiteDirective(false, SiteRule.FORBIDDEN),
          "register_site", new SiteDirective(false, SiteRule.REGISTRATION),
          "guest_site", new SiteDirective(false, SiteRule.NO_GUEST),
          "permit_site", new SiteDirective(false, 0),
          "suspect_site", new SiteDirective(true, SiteRule.SUSPECT),
          "trust_site", new SiteDirective(true, 0));

  /**
   * {@code cf_site}: a rule of the {@code name} directive's kind -- at the end of its list from the
   * file (whose lines apply in order), first at runtime. Returns C's status: 0, or -1 for a value
   * that isn't a site (told to {@code problem}).
   */
  private int addSite(
      String name, String value, Source source, boolean atRuntime, Consumer<String> problem) {
    SiteDirective directive = SITE_DIRECTIVES.get(name);
    List<SiteRule> list = directive.suspect() ? suspectSites : accessSites;
    try {
      SiteRule rule = SiteRule.parse(value, directive.flag());
      list.add(atRuntime ? 0 : list.size(), rule);
      sources.put(name, source);
      return 0;
    } catch (IllegalArgumentException e) {
      problem.accept(e.getMessage());
      return -1;
    }
  }

  /**
   * {@code add_helpfile}: the first two words (split like {@code alias} lines) are the command and
   * the path. C crashes on a line without a path and refuses one longer than an SBUF; a command
   * that is already a help file keeps its first file in C (only the handler is repointed), so a
   * repeat is reported and ignored. A built-in command's name is reported by the command table.
   */
  private void helpFile(String name, String value, Source source, boolean raw) {
    String[] parts =
        ALIAS_SEPARATORS.splitAsStream(value).filter(p -> !p.isEmpty()).toArray(String[]::new);
    if (parts.length < 2) {
      report(Diagnostic.Kind.INVALID_VALUE, name, "needs a command and a path: " + value, source);
      return;
    }
    if (parts[1].length() > CBuffers.SBUF_SIZE) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          name,
          "path longer than " + CBuffers.SBUF_SIZE + " characters: " + parts[1],
          source);
      return;
    }
    for (HelpFileLine line : helpFiles) {
      if (line.command().equals(parts[0])) {
        report(
            Diagnostic.Kind.INVALID_VALUE,
            name,
            parts[0] + " already shows " + line.path() + " (C keeps the first file)",
            source);
        return;
      }
    }
    helpFiles.add(new HelpFileLine(parts[0], parts[1], raw, source));
    sources.put(name + " " + parts[0], source);
  }

  /** {@code cf_cmd_alias}'s parsing; resolving against the command table is the table's job. */
  private void commandAlias(String name, String value, Source source) {
    String[] parts = aliasParts(name, value, source);
    if (parts == null) {
      return;
    }
    if (parts[0].startsWith("__")) {
      report(
          Diagnostic.Kind.INVALID_VALUE,
          name,
          "alias " + parts[0] + " would cause @addcommand conflict",
          source);
      return;
    }
    if (commandAliases.putIfAbsent(parts[0], parts[1]) == null) {
      sources.put(name + " " + parts[0], source);
    }
  }

  /**
   * An alias line's words, split like C's {@code strtok} on {@code " \t=,"} (runs of those
   * characters separate, empty tokens don't exist); {@code null}, reported, if there are fewer than
   * two.
   */
  private String[] aliasParts(String name, String value, Source source) {
    String[] parts =
        ALIAS_SEPARATORS.splitAsStream(value).filter(p -> !p.isEmpty()).toArray(String[]::new);
    if (parts.length < 2) {
      report(Diagnostic.Kind.INVALID_VALUE, name, "invalid original for alias " + value, source);
      return null;
    }
    return parts;
  }

  // --- bad names, and directives kept line by line ---

  /**
   * {@code mudstate.badname_head}: {@code bad_name} adds at the front, {@code good_name} removes.
   */
  private final List<String> badNames = new ArrayList<>();

  /**
   * The lines of directives whose value builds up over several lines and that something outside the
   * configuration reads: the flag sets ({@code player_flags}, ...: resolved by the database, which
   * knows the flag aliases) and {@code log}/{@code log_options} (shown by {@code @list logging}).
   */
  private final Map<String, List<AccessLine>> lines = new HashMap<>();

  private void badName(String value, boolean remove) {
    if (!remove) {
      badNames.add(0, value); // badname_add links it in at the top
      return;
    }
    // badname_remove: the first exact (string_compare) match
    for (int i = 0; i < badNames.size(); i++) {
      if (stringCompare(value, badNames.get(i))) {
        badNames.remove(i);
        return;
      }
    }
  }

  /**
   * {@code string_compare} without a text mode (the configuration has none): case-insensitive
   * (ASCII), runs of spaces counting as one with {@code space_compress}.
   */
  private boolean stringCompare(String a, String b) {
    if (spaceCompress()) {
      return CLocale.toLower(CLocale.compressSpaces(a))
          .equals(CLocale.toLower(CLocale.compressSpaces(b)));
    }
    return CLocale.toLower(a).equals(CLocale.toLower(b));
  }

  /** The {@code bad_name}s ({@code badname_check}'s wildcard patterns), newest first. */
  public List<String> badNames() {
    return Collections.unmodifiableList(badNames);
  }

  private void addLine(String name, String value, Source source) {
    lines.computeIfAbsent(name, k -> new ArrayList<>()).add(new AccessLine(value, source));
    sources.put(name, source);
  }

  /** {@code name}'s lines, in order (see {@link #lines}); empty if it had none. */
  public List<AccessLine> lines(String name) {
    return Collections.unmodifiableList(lines.getOrDefault(name, List.of()));
  }

  /** {@code mudconf.log_options} (the {@code log} directive's bits, {@link LogOptions#EVENTS}). */
  private int logEvents = LogOptions.DEFAULT_EVENTS;

  /** {@code mudconf.log_info} (the {@code log_options} directive's, {@link LogOptions#DATA}). */
  private int logData = LogOptions.DEFAULT_DATA;

  /** {@code log}/{@code log_options}: changes the bits and remembers where; C's status. */
  private int setLog(String name, String value, Source source, Consumer<String> problem) {
    ModifyBits.Result result = modifyLogBits(name, value, problem);
    setLogBits(name, result.bits());
    sources.put(name, source);
    return result.status();
  }

  /** {@code log} or {@code log_options} changed by {@code value}. */
  private ModifyBits.Result modifyLogBits(String name, String value, Consumer<String> tell) {
    return name.equals("log")
        ? LogOptions.modifyBits(LogOptions.EVENTS, logEvents, value, tell)
        : LogOptions.modifyBits(LogOptions.DATA, logData, value, tell);
  }

  private void setLogBits(String name, int bits) {
    if (name.equals("log")) {
      logEvents = bits;
    } else {
      logData = bits;
    }
  }

  /**
   * What is logged ({@code log}): {@link LogOptions#EVENTS}' bits, read live by {@code GameLog}.
   */
  public int logEvents() {
    return logEvents;
  }

  /** {@code log_options}: {@link LogOptions#DATA}'s bits, shown but without effect in jmush. */
  public int logData() {
    return logData;
  }

  /** A line given at runtime ({@code @admin}) to a directive kept line by line. */
  public void addRuntimeLine(String name, String value, Source source) {
    addLine(name, value, source);
  }

  // --- permissions: conftable's flags and rperms (config_access, config_read_access) ---

  /** {@code config_access}/{@code config_read_access} changes, by directive. */
  private final Map<String, Integer> setPermissionChanges = new HashMap<>();

  private final Map<String, Integer> readPermissionChanges = new HashMap<>();

  private final List<ConfigAccessLine> configAccess = new ArrayList<>();

  /** The directives kept as {@link #tableAccess} lines. */
  public static final Set<String> TABLE_ACCESS_DIRECTIVES =
      Set.of(
          "attr_access",
          "attr_cmd_access",
          "flag_access",
          "function_access",
          "list_access",
          "logout_cmd_access",
          "power_access",
          "user_attr_access");

  private final List<TableAccessLine> tableAccess = new ArrayList<>();

  /** A {@link #TABLE_ACCESS_DIRECTIVES} line. */
  public record TableAccessLine(String directive, String value, Source source) {}

  /** The lines that change permissions in the tables the command layer keeps, in order. */
  public List<TableAccessLine> tableAccess() {
    return Collections.unmodifiableList(tableAccess);
  }

  /** A {@code config_access} ({@code read} false) or {@code config_read_access} line. */
  public record ConfigAccessLine(String value, boolean read, Source source) {}

  /**
   * The file's {@code config_access} and {@code config_read_access} lines, in order. Their
   * permission names are {@code access_nametab}'s, which the command layer reads: it applies them
   * through {@link #changePermissions}.
   */
  public List<ConfigAccessLine> configAccess() {
    return Collections.unmodifiableList(configAccess);
  }

  /**
   * Whether {@code cf_set} knows {@code name} (exactly, as C's {@code strcmp}): C's directives,
   * jmush's own, and those modules claimed.
   */
  public boolean isDirective(String name) {
    return ConfigDirectives.byName(name).isPresent()
        || Setting.BY_NAME.containsKey(name)
        || ProductionPatch.byDirective(name) != null
        || name.equals("module")
        || claimed.containsKey(name);
  }

  /**
   * Who may set {@code name} at runtime ({@code @admin}): C's {@code flags}, as {@code CA_*} bits
   * ({@code CA_STATIC}: nobody). jmush's own directives are static -- but {@code
   * isolated_registers}, which God may switch -- and a module's own directives are God's.
   */
  public int setPermissions(String name) {
    Integer changed = setPermissionChanges.get(name);
    if (changed != null) {
      return changed;
    }
    Optional<ConfigDirective> directive = ConfigDirectives.byName(name);
    if (directive.isPresent()) {
      return directive.get().setBits();
    }
    if (name.equals(Setting.ISOLATED_REGISTERS.directive) || claimed.containsKey(name)) {
      return ConfigDirective.CA_GOD;
    }
    return ConfigDirective.CA_STATIC;
  }

  /** Who may read {@code name} with {@code config()}: C's {@code rperms}, as {@code CA_*} bits. */
  public int readPermissions(String name) {
    Integer changed = readPermissionChanges.get(name);
    if (changed != null) {
      return changed;
    }
    return ConfigDirectives.byName(name).map(ConfigDirective::readBits).orElse(0);
  }

  /** Replaces {@code name}'s set ({@code read} false) or read permission bits. */
  public void changePermissions(String name, boolean read, int bits) {
    (read ? readPermissionChanges : setPermissionChanges).put(name, bits);
  }

  // --- cf_set at runtime (@admin) ---

  /**
   * {@code cf_set} while running ({@code @admin}), after the caller has found {@code name} ({@link
   * #isDirective}) and checked {@link #setPermissions}: C's handler for the directive with its
   * runtime behaviour, its messages told to the setter. Returns C's status: {@code 0} set, {@code
   * 1} partly ({@code String truncated}), {@code -1} refused. A site rule goes to the front of its
   * list, as C links runtime entries first; {@code include} and the help files only work at
   * startup. Directives jmush doesn't honor keep their value for {@code config()} only, and their
   * handlers' own checks aren't made. The directives whose tables live elsewhere ({@code access},
   * {@code alias}, {@code flag_alias}, {@code attr_alias}, {@code function_alias}, {@code
   * config_access}, {@code config_read_access}) are the caller's.
   */
  public int setAtRuntime(String name, String value, Source source, Consumer<String> tell) {
    ProductionPatch patch = ProductionPatch.byDirective(name);
    if (patch != null) {
      if (runtimeBool(value) != 0) {
        patches.add(patch);
      } else {
        patches.remove(patch);
      }
      sources.put(name, source);
      return 0;
    }
    if (name.equals("module")) {
      return -1; // modules are installed at startup
    }
    Setting setting = Setting.BY_NAME.get(name);
    if (setting != null) {
      int i = setting.ordinal();
      int status = 0;
      switch (setting.kind) {
        case BOOL -> ints[i] = runtimeBool(value);
        case INT -> {
          OptionalInt read = runtimeInt(catalogEntry(name), value, tell);
          if (read == null) {
            return -1;
          }
          if (read.isPresent()) {
            ints[i] = read.getAsInt();
          }
        }
        case STRING -> {
          if (setting.jmushDescription != null) {
            strings[i] = value;
          } else {
            String[] cut = {value};
            status = runtimeString(catalogEntry(name), cut, tell);
            strings[i] = cut[0];
          }
        }
        case TEXT_MODE -> {
          return -1; // static
        }
      }
      sources.put(name, source);
      return status;
    }
    if (name.equals("bad_name") || name.equals("good_name")) {
      badName(value, name.equals("good_name"));
      sources.put(name, source);
      return 0;
    }
    if (name.equals("log") || name.equals("log_options")) {
      return setLog(name, value, source, tell);
    }
    Optional<ConfigDirective> found = ConfigDirectives.byName(name);
    if (found.isEmpty()) {
      if (!claimed.containsKey(name)) {
        return -1;
      }
      unknownValues.put(name, value);
      sources.put(name, source);
      return 0;
    }
    ConfigDirective directive = found.get();
    switch (name) {
      case "forbid_site",
          "register_site",
          "guest_site",
          "permit_site",
          "suspect_site",
          "trust_site" -> {
        return addSite(name, value, source, true, tell);
      }
      case "include", "helpfile", "raw_helpfile" -> {
        return -1; // only valid during startup
      }
      default -> {
        // a directive jmush doesn't honor yet
      }
    }
    int status = 0;
    switch (directive.handler()) {
      case BOOL -> unhonoredDisplay.put(name, Integer.toString(runtimeBool(value)));
      case INT -> {
        OptionalInt read = runtimeInt(directive, value, tell);
        if (read == null) {
          return -1;
        }
        if (read.isPresent()) {
          unhonoredDisplay.put(name, Integer.toString(read.getAsInt()));
        }
      }
      case STRING -> {
        String[] cut = {value};
        status = runtimeString(directive, cut, tell);
        unhonoredDisplay.put(name, cut[0]);
      }
      case CONST -> {
        return -1; // cf_const refuses any change
      }
      case OTHER -> {
        // recorded only
      }
    }
    unhonoredValues.put(name, value);
    sources.put(name, source);
    return status;
  }

  /** {@code cf_bool} at runtime: like {@link #cfBool}, but nothing to report (C says nothing). */
  private static int runtimeBool(String value) {
    OptionWord word = option(BOOL_WORDS, value);
    return word == null ? 0 : word.value();
  }

  /** {@code search_nametab} over one of {@code conf.c}'s option tables: the entry, or null. */
  private static OptionWord option(List<OptionWord> table, String value) {
    for (OptionWord word : table) {
      if (CLocale.minmatch(value, word.word(), word.minLength())) {
        return word;
      }
    }
    return null;
  }

  /**
   * {@code cf_int} at runtime: {@code null} (refused, told) over the cap; else what {@code sscanf}
   * read, empty if nothing (the value stays, and C still counts it a success).
   */
  private static OptionalInt runtimeInt(
      ConfigDirective directive, String value, Consumer<String> tell) {
    int cap = directive.limit();
    if (cap > 0 && CNumbers.atoi(value) > cap) {
      tell.accept("Value exceeds limit of " + cap);
      return null;
    }
    return CNumbers.scanInt(value);
  }

  /** {@code cf_string} at runtime: cuts {@code value[0]} to its buffer, telling so (status 1). */
  private static int runtimeString(
      ConfigDirective directive, String[] value, Consumer<String> tell) {
    int size = directive.limit();
    if (size > 0 && value[0].length() >= size) {
      value[0] = value[0].substring(0, size - 1);
      tell.accept("String truncated");
      return 1;
    }
    return 0;
  }

  /** The honored directives' names and C defaults, for tests checking them against the catalog. */
  static Map<String, String> honoredDefaults() {
    Map<String, String> defaults = new LinkedHashMap<>();
    for (Setting setting : Setting.values()) {
      defaults.put(setting.directive, setting.cDefault);
    }
    return defaults;
  }
}
