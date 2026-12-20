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
import java.util.Optional;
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
    ParseTo pieces = new ParseTo(searchFor, db.config().spaceCompress());
    String pname = pieces.next('=', ParseTo.STRIP_TS);
    String rest = pieces.rest();
    pname = pname == null || pname.isEmpty() ? "me" : CLocale.toLower(pname);
    String searchType;
    if (rest != null && !rest.isEmpty()) {
      int space = pname.lastIndexOf(' ');
      if (space >= 0) {
        searchType = pname.substring(space + 1);
        pname = pname.substring(0, space);
      } else {
        searchType = pname;
        pname = "";
      }
    } else {
      searchType = "";
    }
    if (pname.length() > 1 && pname.charAt(0) == '"' && pname.charAt(pname.length() - 1) == '"') {
      pname = pname.substring(1, pname.length() - 1);
    } else if (pname.equals("\"")) {
      pname = "";
    }
    Range range = parseRange(db, rest);
    String restriction = range.text() == null ? "" : range.text();

    Search s = new Search();
    s.lowBound = range.low();
    s.highBound = range.high();
    s.wizard = player.hasPower(Power.SEARCH) || AttributeAccess.isWizRoy(db, player);
    int owner;
    if (pname.isEmpty()) {
      owner = s.wizard ? ANY_OWNER : player.getDbRef().number();
    } else if (pname.charAt(0) == '#') {
      MushObject o = db.get(CNumbers.atoi(pname, 1, pname.length()));
      owner =
          MushObject.isGood(o) && o.getType() == ObjectType.PLAYER
              ? o.getDbRef().number()
              : DbRef.NOTHING.number();
    } else if (pname.equals("me")) {
      owner = player.getDbRef().number();
    } else {
      MushObject found = ObjectMatching.lookupPlayer(db, player, pname);
      owner = found == null ? DbRef.NOTHING.number() : found.getDbRef().number();
    }
    if (owner == DbRef.NOTHING.number()) {
      Notify.notify(ctx, player, pname + ": No such player");
      return null;
    }
    s.owner = owner;

    boolean err = false;
    switch (searchType.isEmpty() ? '\0' : searchType.charAt(0)) {
      case '\0' -> {}
      case 'e' -> {
        if (prefix(db, "exits", searchType)) {
          s.name = restriction;
          s.type = ObjectType.EXIT.ordinal();
        } else if (prefix(db, "evaluate", searchType)) {
          s.eval = restriction;
        } else if (prefix(db, "eplayer", searchType)) {
          s.type = ObjectType.PLAYER.ordinal();
          s.eval = restriction;
        } else if (prefix(db, "eroom", searchType)) {
          s.type = ObjectType.ROOM.ordinal();
          s.eval = restriction;
        } else if (prefix(db, "eobject", searchType) || prefix(db, "ething", searchType)) {
          s.type = ObjectType.THING.ordinal();
          s.eval = restriction;
        } else if (prefix(db, "eexit", searchType)) {
          s.type = ObjectType.EXIT.ordinal();
          s.eval = restriction;
        } else {
          err = true;
        }
      }
      case 'f' -> {
        if (prefix(db, "flags", searchType)) {
          if (!convertFlags(ctx, player, restriction, s)) {
            return null;
          }
        } else {
          err = true;
        }
      }
      case 'n' -> {
        if (prefix(db, "name", searchType)) {
          s.name = restriction;
        } else {
          err = true;
        }
      }
      case 'o' -> {
        if (prefix(db, "objects", searchType)) {
          s.name = restriction;
          s.type = ObjectType.THING.ordinal();
        } else {
          err = true;
        }
      }
      case 'p' -> {
        if (prefix(db, "players", searchType)) {
          s.name = restriction;
          s.type = ObjectType.PLAYER.ordinal();
          if (pname.isEmpty()) {
            s.owner = ANY_OWNER;
          }
        } else if (prefix(db, "parent", searchType)) {
          s.parent = Matching.matchControlled(ctx, restriction);
          if (!MushObject.isGood(s.parent)) {
            return null;
          }
          if (pname.isEmpty()) {
            s.owner = ANY_OWNER;
          }
        } else if (prefix(db, "power", searchType)) {
          // decode_power: C's table holds the names lowercased and looks them up as given
          Optional<Power> p =
              restriction.equals(CLocale.toLower(restriction))
                  ? Power.forName(restriction)
                  : Optional.empty();
          if (p.isEmpty()) {
            Notify.notify(ctx, player, restriction + ": Power not found.");
            return null;
          }
          s.power = p.get();
        } else {
          err = true;
        }
      }
      case 'r' -> {
        if (prefix(db, "rooms", searchType)) {
          s.name = restriction;
          s.type = ObjectType.ROOM.ordinal();
        } else {
          err = true;
        }
      }
      case 't' -> {
        if (prefix(db, "type", searchType)) {
          if (!restriction.isEmpty()) {
            if (prefix(db, "rooms", restriction)) {
              s.type = ObjectType.ROOM.ordinal();
            } else if (prefix(db, "exits", restriction)) {
              s.type = ObjectType.EXIT.ordinal();
            } else if (prefix(db, "objects", restriction) || prefix(db, "things", restriction)) {
              s.type = ObjectType.THING.ordinal();
            } else if (prefix(db, "garbage", restriction)) {
              s.type = ObjectType.GARBAGE.ordinal();
            } else if (prefix(db, "players", restriction)) {
              s.type = ObjectType.PLAYER.ordinal();
              if (pname.isEmpty()) {
                s.owner = ANY_OWNER;
              }
            } else {
              Notify.notify(ctx, player, restriction + ": unknown type");
              return null;
            }
          }
        } else if (prefix(db, "things", searchType)) {
          s.name = restriction;
          s.type = ObjectType.THING.ordinal();
        } else {
          err = true;
        }
      }
      case 'z' -> {
        if (prefix(db, "zone", searchType)) {
          s.zone = Matching.matchControlled(ctx, restriction);
          if (!MushObject.isGood(s.zone)) {
            return null;
          }
          if (pname.isEmpty()) {
            s.owner = ANY_OWNER;
          }
        } else {
          err = true;
        }
      }
      default -> err = true;
    }
    if (err) {
      Notify.notify(ctx, player, searchType + ": unknown class");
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
   * restriction is evaluated per object with {@code ##} replaced by its dbref -- not traced ({@code
   * EV_NOTRACE}), and with the function invocation count reset for each object.
   */
  public List<MushObject> perform(ExecutionContext ctx) {
    Database db = ctx.database();
    CommandState state = ctx.command();
    int savedInvocations = state.invocationCount();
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
      if (eval != null) {
        if (thing.getType() == ObjectType.GARBAGE) {
          continue;
        }
        String text = StringUtils.replaceString("##", thing.getDbRef().toString(), eval);
        // EV_NOTRACE: deliberately not MushcodeParser.evaluate, which would trace
        Value result = ctx.parser().parseCached(text, EvalFlags.DEFAULT).evaluateExpression(ctx);
        if (result.asString().isEmpty() || !result.isTruthy(ctx)) {
          continue;
        }
      }
      found.add(thing);
    }
    state.restoreInvocations(savedInvocations);
    return found;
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
    if (!Money.payFor(db, player, db.config().searchCost())) {
      Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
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
