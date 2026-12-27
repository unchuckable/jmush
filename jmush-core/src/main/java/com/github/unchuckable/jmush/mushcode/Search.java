package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code walkdb.c}'s database walks: {@code search_setup}/{@code search_perform} (shared by {@code
 * @search} and {@code search()}), {@code get_stats} ({@code @stats}, {@code stats()}) and {@code
 * parse_range}. Objects are walked by dbref, as C's {@code olist} keeps them.
 */
public final class Search {

  /** C's {@code ANY_OWNER}: no owner restriction. */
  private static final int ANY_OWNER = -2;

  /** C's {@code NOTYPE}: no type restriction. */
  private static final int NO_TYPE = -1;

  /**
   * C's {@code TYPE_*} number of each {@code object_types} entry; 6 is a GOD-only type no object
   * has.
   */
  private static final char[] TYPE_LETTERS = {'R', ' ', 'E', 'P', '+', '_', '#'};

  private static final boolean[] TYPE_GOD_ONLY = {false, false, false, false, true, false, true};

  private int lowBound;
  private int highBound;
  private boolean wizard;
  private int owner;
  private String name;
  private String eval;
  private int type = NO_TYPE;
  private MushObject parent;
  private MushObject zone;
  private final Set<Flag> flags = EnumSet.noneOf(Flag.class);
  private Power power;

  private Search() {}

  /** The type a search is restricted to ({@code s_rst_type}), or {@code null} for any. */
  public ObjectType type() {
    return type >= 0 && type < ObjectType.values().length ? ObjectType.values()[type] : null;
  }

  /** Whether a type restriction other than {@link #type()} is in force (C's type 6). */
  public boolean impossibleType() {
    return type >= ObjectType.values().length;
  }

  /** {@code s_wizard}: the searcher may search everyone's objects (and sees players' locations). */
  public boolean wizard() {
    return wizard;
  }

  /** A {@code parse_range} result: the text before the first comma, and the dbref bounds. */
  public record Range(String text, int low, int high) {}

  /**
   * {@code parse_range}: {@code text[,low[,high]]}, the bounds read with {@code atoi} after spaces
   * and a {@code #}, low at least 0 and high at most the last dbref; without a comma the whole
   * database.
   */
  public static Range parseRange(Database db, String text) {
    int last = db.top() - 1;
    if (text == null || text.isEmpty()) {
      return new Range(text, 0, last);
    }
    boolean compress = db.config().spaceCompress();
    ParseTo pieces = new ParseTo(text, compress);
    String name = pieces.next(',', ParseTo.STRIP_TS);
    String rest = pieces.rest();
    if (rest == null || rest.isEmpty()) {
      return new Range(name, 0, last);
    }
    String lowText = pieces.next(',', ParseTo.STRIP_TS);
    String highText = pieces.rest();
    int high = last;
    if (highText != null && !highText.isEmpty()) {
      high = Math.min(bound(highText), last);
    }
    int low = Math.max(bound(lowText), 0);
    return new Range(name, low, high);
  }

  private static int bound(String text) {
    int i = CLocale.skipSpace(text, 0);
    if (i < text.length() && text.charAt(i) == '#') {
      i++;
    }
    return CNumbers.atoi(text, i, text.length());
  }

  /**
   * {@code search_setup}: {@code [player] [class]=[restriction][,low[,high]]}, checked and paid for
   * ({@code search_cost}); {@code null} after telling the executor why not.
   */
  public static Search setup(ExecutionContext ctx, String searchFor) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    Request request = Request.parse(db, searchFor);
    Search s = new Search();
    s.lowBound = request.range.low();
    s.highBound = request.range.high();
    s.wizard = player.hasPower(Power.SEARCH) || AttributeAccess.isWizRoy(db, player);
    s.owner = s.findOwner(db, player, request.playerName);
    if (s.owner == DbRef.NOTHING.number()) {
      Notify.notify(ctx, player, request.playerName + ": No such player");
      return null;
    }
    if (!s.restrict(ctx, player, request)) {
      return null;
    }
    if (!s.wizard
        && s.type != ObjectType.PLAYER.ordinal()
        && s.owner != player.getDbRef().number()
        && s.owner != ANY_OWNER) {
      Notify.notify(ctx, player, "You need a search warrant to do that!");
      return null;
    }
    int cost = db.config().searchCost();
    if (!Money.payFor(db, player, cost)) {
      Notify.notify(
          ctx,
          player,
          "You don't have enough "
              + db.config().moneyNamePlural()
              + " to search. (You need "
              + cost
              + ")");
      return null;
    }
    return s;
  }

  /**
   * A search as typed; {@code playerName} is empty if a class but no player is given, {@code
   * searchClass} if there's nothing after the {@code =}.
   */
  private record Request(String playerName, String searchClass, Range range) {

    static Request parse(Database db, String searchFor) {
      ParseTo pieces = new ParseTo(searchFor, db.config().spaceCompress());
      String first = pieces.next('=', ParseTo.STRIP_TS);
      String rest = pieces.rest();
      String playerName = first == null || first.isEmpty() ? "me" : CLocale.toLower(first);
      String searchClass = "";
      if (rest != null && !rest.isEmpty()) {
        int space = playerName.lastIndexOf(' ');
        searchClass = playerName.substring(space + 1);
        playerName = space >= 0 ? playerName.substring(0, space) : "";
      }
      return new Request(unquoted(playerName), searchClass, parseRange(db, rest));
    }

    private static String unquoted(String name) {
      if (name.equals("\"")) {
        return "";
      }
      boolean quoted = name.length() > 1 && name.startsWith("\"") && name.endsWith("\"");
      return quoted ? name.substring(1, name.length() - 1) : name;
    }

    String restriction() {
      return range.text() == null ? "" : range.text();
    }
  }

  /** The dbref number of the player called {@code name} here, {@link #ANY_OWNER}, or -1. */
  private int findOwner(Database db, MushObject player, String name) {
    if (name.isEmpty()) {
      return wizard ? ANY_OWNER : player.getDbRef().number();
    }
    if (name.equals("me")) {
      return player.getDbRef().number();
    }
    MushObject found;
    if (name.charAt(0) == '#') {
      found = db.get(CNumbers.atoi(name, 1, name.length()));
      if (!MushObject.isGood(found) || found.getType() != ObjectType.PLAYER) {
        found = null;
      }
    } else {
      found = ObjectMatching.lookupPlayer(db, player, name);
    }
    return found == null ? DbRef.NOTHING.number() : found.getDbRef().number();
  }

  /** The classes, in the order C tries them: a word means the first it's the start of. */
  private static final List<String> CLASSES =
      List.of(
          "exits",
          "evaluate",
          "eplayer",
          "eroom",
          "eobject",
          "ething",
          "eexit",
          "flags",
          "name",
          "objects",
          "players",
          "parent",
          "power",
          "rooms",
          "type",
          "things",
          "zone");

  /** {@code type=}'s words, in C's order. */
  private static final List<String> TYPES =
      List.of("rooms", "exits", "objects", "things", "garbage", "players");

  /** The first of {@code words} that {@code given} is the start of; empty if none is. */
  private static String firstPrefixed(Database db, List<String> words, String given) {
    for (String word : words) {
      if (prefix(db, word, given)) {
        return word;
      }
    }
    return "";
  }

  /** Takes over the class and its restriction; {@code false} after saying what's wrong with it. */
  private boolean restrict(ExecutionContext ctx, MushObject player, Request request) {
    if (request.searchClass.isEmpty()) {
      return true;
    }
    Database db = ctx.database();
    String restriction = request.restriction();
    // these look at everyone's objects unless a player is named
    boolean everyones = request.playerName.isEmpty();
    switch (firstPrefixed(db, CLASSES, request.searchClass)) {
      case "exits" -> byName(ObjectType.EXIT, restriction);
      case "objects", "things" -> byName(ObjectType.THING, restriction);
      case "rooms" -> byName(ObjectType.ROOM, restriction);
      case "players" -> {
        byName(ObjectType.PLAYER, restriction);
        owner = everyones ? ANY_OWNER : owner;
      }
      case "name" -> name = restriction;
      case "evaluate" -> eval = restriction;
      case "eplayer" -> byEval(ObjectType.PLAYER, restriction);
      case "eroom" -> byEval(ObjectType.ROOM, restriction);
      case "eobject", "ething" -> byEval(ObjectType.THING, restriction);
      case "eexit" -> byEval(ObjectType.EXIT, restriction);
      case "flags" -> {
        return convertFlags(ctx, player, restriction, this);
      }
      case "parent" -> {
        parent = Matching.matchControlled(ctx, restriction);
        owner = everyones ? ANY_OWNER : owner;
        return MushObject.isGood(parent);
      }
      case "zone" -> {
        zone = Matching.matchControlled(ctx, restriction);
        owner = everyones ? ANY_OWNER : owner;
        return MushObject.isGood(zone);
      }
      case "power" -> {
        return byPower(ctx, player, restriction);
      }
      case "type" -> {
        return byType(ctx, player, restriction, everyones);
      }
      default -> {
        Notify.notify(ctx, player, request.searchClass + ": unknown class");
        return false;
      }
    }
    return true;
  }

  private void byName(ObjectType type, String name) {
    this.type = type.ordinal();
    this.name = name;
  }

  private void byEval(ObjectType type, String eval) {
    this.type = type.ordinal();
    this.eval = eval;
  }

  private boolean byPower(ExecutionContext ctx, MushObject player, String name) {
    // decode_power: C's table holds the names lowercased and looks them up as given
    power = name.equals(CLocale.toLower(name)) ? Power.forName(name).orElse(null) : null;
    if (power == null) {
      Notify.notify(ctx, player, name + ": Power not found.");
      return false;
    }
    return true;
  }

  private boolean byType(ExecutionContext ctx, MushObject player, String word, boolean everyones) {
    if (word.isEmpty()) {
      return true;
    }
    ObjectType found =
        switch (firstPrefixed(ctx.database(), TYPES, word)) {
          case "rooms" -> ObjectType.ROOM;
          case "exits" -> ObjectType.EXIT;
          case "objects", "things" -> ObjectType.THING;
          case "garbage" -> ObjectType.GARBAGE;
          case "players" -> ObjectType.PLAYER;
          default -> null;
        };
    if (found == null) {
      Notify.notify(ctx, player, word + ": unknown type");
      return false;
    }
    type = found.ordinal();
    if (found == ObjectType.PLAYER && everyones) {
      owner = ANY_OWNER;
    }
    return true;
  }

  /** {@code string_prefix(full, given)}: {@code given} starts {@code full}, ignoring case. */
  private static boolean prefix(Database db, String full, String given) {
    return NameMatching.stringPrefix(db.text(), full, 0, given);
  }

  /**
   * {@code convert_flags}: each letter an object type ({@code object_types}) or a flag ({@code
   * gen_flags}), those the searcher may not list counting as unknown.
   */
  private static boolean convertFlags(
      ExecutionContext ctx, MushObject player, String letters, Search s) {
    Database db = ctx.database();
    boolean wizard = AttributeAccess.isWizard(db, player);
    boolean god = AttributeAccess.isGod(player);
    int type = NO_TYPE;
    Set<Flag> found = EnumSet.noneOf(Flag.class);
    for (int i = 0; i < letters.length(); i++) {
      char c = letters.charAt(i);
      int t = -1;
      for (int k = 0; k < TYPE_LETTERS.length; k++) {
        if (TYPE_LETTERS[k] == c && (!TYPE_GOD_ONLY[k] || god)) {
          t = k;
          break;
        }
      }
      if (t >= 0) {
        if (type != NO_TYPE && type != t) {
          Notify.notify(ctx, player, c + ": Conflicting type specifications.");
          return false;
        }
        type = t;
        continue;
      }
      Flag flag = Flag.forSymbol(c).orElse(null);
      boolean listable =
          flag != null
              && switch (flag.visibility()) {
                case PUBLIC -> true;
                case WIZARD -> wizard;
                case GOD -> god;
              };
      if (!listable) {
        Notify.notify(ctx, player, c + ": Flag unknown or not valid for specified object type");
        return false;
      }
      found.add(flag);
    }
    s.flags.clear();
    s.flags.addAll(found);
    s.type = type;
    return true;
  }

  /**
   * {@code search_perform}: the objects passing every restriction, by dbref. An {@code eval}
   * restriction is evaluated per object with {@code ##} replaced by its dbref ({@link EvalTest}) --
   * not traced ({@code EV_NOTRACE}), and with the function invocation count reset for each object.
   */
  public List<MushObject> perform(ExecutionContext ctx) {
    Database db = ctx.database();
    CommandState state = ctx.command();
    int savedInvocations = state.invocationCount();
    EvalTest test = eval == null ? null : new EvalTest(ctx.parser(), eval);
    List<MushObject> found = new ArrayList<>();
    for (int i = lowBound; i <= highBound; i++) {
      MushObject thing = db.get(i);
      if (thing == null) {
        continue;
      }
      state.restoreInvocations(savedInvocations);
      if (type != NO_TYPE && type != thing.getType().ordinal()) {
        continue;
      }
      if (owner != ANY_OWNER && owner != thing.getOwner().number()) {
        continue;
      }
      if (parent != null && !parent.getDbRef().equals(thing.getParent())) {
        continue;
      }
      if (zone != null && !zone.getDbRef().equals(thing.getZone())) {
        continue;
      }
      if (!thing.getFlags().containsAll(flags)) {
        continue;
      }
      if (power != null && !thing.hasPower(power)) {
        continue;
      }
      if (name != null && !NameMatching.stringPrefix(db.text(), thing.getName(), 0, name)) {
        continue;
      }
      if (test != null) {
        if (thing.getType() == ObjectType.GARBAGE) {
          continue;
        }
        // EV_NOTRACE: deliberately not MushcodeParser.evaluate, which would trace
        Value result = test.expressionFor(thing.getDbRef()).evaluateExpression(ctx);
        if (result.asString().isEmpty() || !result.isTruthy(ctx)) {
          continue;
        }
      }
      found.add(thing);
    }
    state.restoreInvocations(savedInvocations);
    return found;
  }

  /**
   * An {@code eval} restriction, parsed once for all objects where that can't be told from C's
   * replacing {@code ##} in the text ({@link MushcodeParser#parseBound}), else once per object. The
   * replaced texts never go into the parse cache: a search of the whole database would push out
   * everything else.
   */
  private static final class EvalTest {
    private final MushcodeParser parser;
    private final String text;
    private final SearchedObject object = new SearchedObject();

    /** The one parse for every object, or {@code null}. */
    private final Expression shared;

    EvalTest(MushcodeParser parser, String text) {
      this.parser = parser;
      this.text = text;
      this.shared = parser.parseBound(text, EvalFlags.DEFAULT, object);
    }

    /** What to evaluate for the object {@code ref}, before asking for the next one. */
    Expression expressionFor(DbRef ref) {
      if (shared != null) {
        object.dbref = Value.ofDbRef(ref);
        return shared;
      }
      return parser.parse(StringUtils.replaceString("##", ref.toString(), text), EvalFlags.DEFAULT);
    }
  }

  /** {@code ##} in an {@link EvalTest}: the object being tested. */
  private static final class SearchedObject implements Expression {
    private Value dbref;

    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return dbref;
    }

    @Override
    public boolean isConstant() {
      return false;
    }

    @Override
    public String toString() {
      return "##";
    }
  }

  /** {@code STATS}: the counts {@code get_stats} gathers, in {@code stats()}' order. */
  public record Stats(
      int total,
      int rooms,
      int exits,
      int things,
      int players,
      int unknown,
      int going,
      int garbage) {}

  /**
   * {@code get_stats}: the objects owned by {@code who} (all of them for {@code null}) by type,
   * checked ({@code Controls} or Stat_Any) and paid for; {@code null} after telling the executor
   * why not.
   */
  public static Stats stats(ExecutionContext ctx, MushObject who) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    if (MushObject.isGood(who)
        && !AttributeAccess.controls(ctx, player, who)
        && !player.hasPower(Power.STAT_ANY)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return null;
    }
    if (!Payment.payOrTell(ctx, player, db.config().searchCost())) {
      return null;
    }
    int total = 0;
    int rooms = 0;
    int exits = 0;
    int things = 0;
    int players = 0;
    int unknown = 0;
    int going = 0;
    int garbage = 0;
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x == null || (who != null && !who.getDbRef().equals(x.getOwner()))) {
        continue;
      }
      total++;
      if (x.hasFlag(Flag.GOING) && x.getType().isGood()) {
        going++;
        continue;
      }
      switch (x.getType()) {
        case ROOM -> rooms++;
        case EXIT -> exits++;
        case THING -> things++;
        case PLAYER -> players++;
        case GARBAGE -> garbage++;
        default -> unknown++;
      }
    }
    return new Stats(total, rooms, exits, things, players, unknown, going, garbage);
  }
}
