package com.github.unchuckable.jmush.bench;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Evaluating representative softcode, as one command each: a fresh {@code ExecutionContext}
 * (command state, limits) around a pre-parsed expression -- jmush's parse-once/evaluate-many
 * path. {@link #parse} measures the parser on its own. Run with {@code -prof gc} to see bytes
 * allocated per evaluation ({@code gc.alloc.rate.norm}).
 *
 * <p>The world: a player #1 and an object #2 ("lib") holding the attribute "functions" the
 * u()/map()/fold()/filter() cases call, both in room #3 -- so {@link #ufunByName} can find lib the
 * way softcode often names objects, through {@code match.c}'s full lookup rather than a dbref. The structural functions nearly all softcode runs through (dispatch,
 * iter/map/fold/filter, u(), switch, registers, get) each have a case here: they get special
 * scrutiny, since their cost multiplies across every command.
 *
 * <p>Three forks by default: whether the JIT's escape analysis removes a short-lived object
 * depends on inlining decisions that can differ between JVM runs of the same code, so one fork
 * can land on either of two allocation levels. Compare per-fork figures (JMH prints them), not just
 * the average, before concluding a change made something better or worse.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class EvalBenchmark {

  private static final String ARITHMETIC = "add(mul(3,4),sub(10,2),div(9,3),fdiv(1,3))";
  private static final String STRINGS = "cat(ucstr(abc),strlen(hello world),mid(abcdef,2,3))";
  private static final String ITER = "iter(lnum(100),add(##,1))";
  /** Stored lists of 100 dbrefs and of 100 words, with a cheap body. */
  private static final String ITER_DBREFS = "iter(get(#2/MEMBERS),owner(##))";
  private static final String ITER_WORDS = "iter(get(#2/WORDS),strlen(##))";
  private static final String MAP_DBREFS = "map(#2/OWNER,get(#2/MEMBERS))";
  /** Results with a fraction, formatted as C's {@code %.6f}, and one read back. */
  private static final String DECIMALS = "[fdiv(1,3)] [add(0.1,0.2)] [mul(fdiv(10,4),1.25)]";
  private static final String WORDS = "words(get(#2/WORDS))";
  private static final String MEMBER = "member(get(#2/WORDS),nowhere)";
  private static final String LADD = "ladd(get(#2/NUMBERS))";
  private static final String LMAX = "lmax(get(#2/NUMBERS))";
  private static final String LOR = "lor(get(#2/WORDS))";
  private static final String UFUN = "u(#2/ADD2,1,2)";
  /** {@code ADD2} inherited from two levels up. */
  private static final String INHERITED = "u(#5/ADD2,1,2)";

  private static final String UFUN_BY_NAME = "u(lib/ADD2,1,2)";
  private static final String MAP = "map(#2/WRAP,lnum(100))";
  private static final String RECURSION = "u(#2/REC,20)";
  private static final String SORT = "sort(iter(lnum(100),mod(mul(##,37),101)))";
  private static final String SWITCH = "switch(%n,bar,1,baz,2,B*,3,4)";
  private static final String CASE_SWITCHALL = "[case(%n,bar,1,Bench,2,3)][switchall(%n,B*,x,*h,#$,z)]";
  private static final String PARSE = "parse(lnum(20),add(##,#@))";
  private static final String VARIABLES = "[setx(count,abc)][x(count)]-%_<count>-[x(COUNT)]";
  private static final String REGISTERS = "[setq(1,abc)][setr(2,%q1%q1)]-%q2-[strlen(%q2)]";
  private static final String GET = "get(#2/WRAP)[get(me/NOTHING)]";
  /** Lower-case names, as most softcode writes them. */
  private static final String VGET = "v(note)";

  /** On an object with many attributes: a write must not walk through them. */
  private static final String SET = "set(#6,counter:1)";

  /** A pattern most of an object's 1000 attributes don't match. */
  private static final String LATTR = "lattr(#6/STAT.*)";

  /** An evaluated restriction over 1000 objects, whose {@code ##} is each one's dbref. */
  private static final String SEARCH_EVAL =
      "search(ething=\\[strmatch(get(##/KIND),voucher)\\],100)";

  private static final String FOLD = "fold(#2/ADD2,lnum(100),0)";
  private static final String FILTER = "filter(#2/ODD,lnum(100))";
  private static final String ANSI = "[ansi(rh,%n)] %xgok%xn [strlen(ansi(b,abc))] [ljust(%xrx,5)]";
  private static final String DBREFS = "[num(me)] %# %! [loc(me)] [lcon(here)] [owner(#2)]";

  /** A formatting attribute closer in size to real softcode than the one-liners above. */
  private static final String UFUN_LARGE = "u(#2/FORMAT,alpha beta gamma,42)";

  private static final String MIXED =
      "[setq(0,lnum(20))][iter(%q0,switch(mod(##,3),0,fizz,1,[u(#2/ADD2,##,%q0)],##))]";

  private MushcodeParser parser;
  private Database db;
  private MushObject player;
  private Expression arithmetic;
  private Expression strings;
  private Expression iter;
  private Expression iterDbrefs;
  private Expression iterWords;
  private Expression mapDbrefs;
  private Expression decimals;
  private Expression words;
  private Expression member;
  private Expression ladd;
  private Expression lmax;
  private Expression lor;
  private Expression ufun;
  private Expression inherited;
  private Expression ufunByName;
  private Expression map;
  private Expression recursion;
  private Expression sort;
  private Expression mixed;
  private Expression switchExpr;
  private Expression caseSwitchall;
  private Expression parseLoop;
  private Expression registers;
  private Expression variables;
  private Expression get;
  private Expression vget;
  private Expression setLarge;
  private Expression lattr;
  private Expression searchEval;
  private Expression fold;
  private Expression filter;
  private Expression ansi;
  private Expression dbrefs;
  private Expression ufunLarge;

  @Setup
  public void setUp() {
    List<Class<?>> providers = new ArrayList<>(BuiltinFunctions.providers());
    providers.addAll(BuiltinCommands.functionProviders()); // set()
    parser = new MushcodeParser(FunctionRegistry.build(providers));
    db = new Database();
    player =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setOwner(DbRef.of(1))
            .setName("Bench")
            .setType(ObjectType.PLAYER);
    MushObject lib =
        new MushObject().setDbRef(DbRef.of(2)).setOwner(DbRef.of(1)).setName("lib");
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setOwner(DbRef.of(1))
            .setName("Hall")
            .setType(ObjectType.ROOM);
    db.add(player).add(lib).add(room);
    db.add(
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setOwner(DbRef.of(1))
            .setName("middle")
            .setParent(lib.getDbRef()));
    db.add(
        new MushObject()
            .setDbRef(DbRef.of(5))
            .setOwner(DbRef.of(1))
            .setName("child")
            .setParent(DbRef.of(4)));
    MushObject data =
        new MushObject().setDbRef(DbRef.of(6)).setOwner(DbRef.of(1)).setName("data");
    db.add(data);
    for (int i = 0; i < 1000; i++) {
      set(data, "VALUE." + i, "1");
    }
    for (int i = 0; i < 20; i++) {
      set(data, "STAT." + i, "1");
    }
    for (int i = 100; i < 1100; i++) {
      MushObject thing =
          new MushObject().setDbRef(DbRef.of(i)).setOwner(DbRef.of(1)).setName("thing");
      db.add(thing);
      set(thing, "KIND", i % 50 == 0 ? "voucher" : "other");
    }
    player.setPennies(Integer.MAX_VALUE); // searches cost
    set(player, "NOTE", "some text");
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, lib, room.getDbRef());
    set(lib, "ADD2", "[add(%0,%1)]");
    set(lib, "WRAP", "<%0>");
    set(lib, "REC", "[ifelse(%0,[u(#2/REC,dec(%0))]-%0,done)]");
    set(lib, "ODD", "[mod(%0,2)]");
    set(lib, "OWNER", "[owner(%0)]");
    set(lib, "MEMBERS", "#1 #2 #3 #4 #5 ".repeat(20).trim());
    set(lib, "NUMBERS", "1 22 333 4.5 0.125 ".repeat(20).trim());
    set(lib, "WORDS", "alpha beta gamma delta epsilon ".repeat(20).trim());
    set(
        lib,
        "FORMAT",
        "[setq(0,ucstr(first(%0)))][setq(1,words(%0))]%q0: [ljust(rest(%0),20,.)]"
            + "[rjust(add(%1,%q1),6)]%r[switch(%q1,1,one word,2,two words,[%q1] words)] --"
            + " [iter(%0,[capstr(##)]#@,%b,\\,%b)] [ifelse(gt(%1,10),big,small)]"
            + " [center(%n,10,-)]");
    arithmetic = parser.parse(ARITHMETIC);
    strings = parser.parse(STRINGS);
    iter = parser.parse(ITER);
    iterDbrefs = parser.parse(ITER_DBREFS);
    iterWords = parser.parse(ITER_WORDS);
    mapDbrefs = parser.parse(MAP_DBREFS);
    decimals = parser.parse(DECIMALS);
    words = parser.parse(WORDS);
    member = parser.parse(MEMBER);
    ladd = parser.parse(LADD);
    lmax = parser.parse(LMAX);
    lor = parser.parse(LOR);
    ufun = parser.parse(UFUN);
    inherited = parser.parse(INHERITED);
    ufunByName = parser.parse(UFUN_BY_NAME);
    map = parser.parse(MAP);
    recursion = parser.parse(RECURSION);
    sort = parser.parse(SORT);
    mixed = parser.parse(MIXED);
    switchExpr = parser.parse(SWITCH);
    caseSwitchall = parser.parse(CASE_SWITCHALL);
    parseLoop = parser.parse(PARSE);
    registers = parser.parse(REGISTERS);
    variables = parser.parse(VARIABLES);
    get = parser.parse(GET);
    vget = parser.parse(VGET);
    setLarge = parser.parse(SET);
    lattr = parser.parse(LATTR);
    searchEval = parser.parse(SEARCH_EVAL);
    fold = parser.parse(FOLD);
    filter = parser.parse(FILTER);
    ansi = parser.parse(ANSI);
    dbrefs = parser.parse(DBREFS);
    ufunLarge = parser.parse(UFUN_LARGE);
    run(setLarge);
    if (data.getAttribute(db.attributes().lookup("COUNTER")) == null) {
      throw new IllegalStateException("set() wrote nothing");
    }
    String found = run(searchEval).asString();
    if (found.split(" ").length != 20) {
      throw new IllegalStateException("search() found " + found);
    }
  }

  private void set(MushObject object, String name, String text) {
    AttributeDefinition attribute = db.attributes().getOrCreate(name).orElseThrow();
    object.setAttribute(attribute, text);
  }

  private Value run(Expression expression) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).database(db).player(player).build();
    return expression.evaluateExpression(ctx);
  }

  @Benchmark
  public Value arithmetic() {
    return run(arithmetic);
  }

  @Benchmark
  public Value strings() {
    return run(strings);
  }

  @Benchmark
  public Value iter() {
    return run(iter);
  }

  @Benchmark
  public Value iterDbrefs() {
    return run(iterDbrefs);
  }

  @Benchmark
  public Value iterWords() {
    return run(iterWords);
  }

  @Benchmark
  public Value mapDbrefs() {
    return run(mapDbrefs);
  }

  @Benchmark
  public Value decimals() {
    return run(decimals);
  }

  @Benchmark
  public Value words() {
    return run(words);
  }

  @Benchmark
  public Value member() {
    return run(member);
  }

  @Benchmark
  public Value ladd() {
    return run(ladd);
  }

  @Benchmark
  public Value lmax() {
    return run(lmax);
  }

  @Benchmark
  public Value lor() {
    return run(lor);
  }

  @Benchmark
  public Value ufun() {
    return run(ufun);
  }

  @Benchmark
  public Value inherited() {
    return run(inherited);
  }

  @Benchmark
  public Value ufunByName() {
    return run(ufunByName);
  }

  @Benchmark
  public Value map() {
    return run(map);
  }

  @Benchmark
  public Value recursion() {
    return run(recursion);
  }

  @Benchmark
  public Value sort() {
    return run(sort);
  }

  @Benchmark
  public Value mixed() {
    return run(mixed);
  }

  @Benchmark
  public Value vget() {
    return run(vget);
  }

  @Benchmark
  public Value setLarge() {
    return run(setLarge);
  }

  @Benchmark
  public Value switchCase() {
    return run(switchExpr);
  }

  @Benchmark
  public Value caseSwitchall() {
    return run(caseSwitchall);
  }

  /** {@code parse()} parses its body afresh per element: C substitutes {@code ##} textually. */
  @Benchmark
  public Value parseLoop() {
    return run(parseLoop);
  }

  @Benchmark
  public Value registers() {
    return run(registers);
  }

  /** {@code setx()}/{@code x()}/{@code %_}: x-variables, read like registers. */
  @Benchmark
  public Value variables() {
    return run(variables);
  }

  @Benchmark
  public Value get() {
    return run(get);
  }

  @Benchmark
  public Value lattr() {
    return run(lattr);
  }

  @Benchmark
  public Value searchEval() {
    return run(searchEval);
  }

  @Benchmark
  public Value fold() {
    return run(fold);
  }

  @Benchmark
  public Value filter() {
    return run(filter);
  }

  /** Color codes: {@code %x}, {@code ansi()} and a visible-length measurement. */
  @Benchmark
  public Value ansi() {
    return run(ansi);
  }

  /** Dbref results: {@code %#}, {@code %!} and object functions returning dbrefs or lists of them. */
  @Benchmark
  public Value dbrefs() {
    return run(dbrefs);
  }

  @Benchmark
  public Value ufunLarge() {
    return run(ufunLarge);
  }

  /** An action list's text, which comes again each time its {@code $}-command is typed. */
  @Benchmark
  public Value commandText() {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).database(db).player(player).build();
    return parser.evaluateCommand(ctx, MIXED, EvalFlags.DEFAULT);
  }

  @Benchmark
  public Expression parse() {
    return parser.parse(MIXED);
  }
}
