package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The production-patch functions ({@code PatchFunctions}), built from {@code
 * denver-functions.txt}'s descriptions -- no oracle to check them against -- and their switches.
 */
class PatchFunctionsTest {

  @TempDir Path dir;

  private Database db;
  private MushcodeParser parser;
  private MushObject god;

  /** Every patch switched on. */
  @BeforeEach
  void allPatchesOn() throws IOException {
    use(
        Arrays.stream(ProductionPatch.values())
            .filter(ProductionPatch::switched)
            .map(p -> p.directive() + " yes\n")
            .collect(Collectors.joining()));
  }

  private void use(String conf) throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), conf);
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    db = new Database(config);
    parser = new MushcodeParser(TestParsers.BUILTINS.forConfig(config), config);
    god = new MushObject().setName("God").setDbRef(DbRef.of(1));
    db.add(god);
  }

  private String eval(String code) {
    return evalAs(god, code);
  }

  private ExecutionContext lastContext;

  private String evalAs(MushObject player, String code) {
    lastContext = ExecutionContext.builder().parser(parser).database(db).player(player).build();
    return parser.parse(code).evaluateExpression(lastContext).asString();
  }

  /** #2 a wizard player, #3 a thing it owns, #4 a mortal player. */
  private MushObject[] world() {
    MushObject wizard =
        new MushObject()
            .setName("Wiz")
            .setDbRef(DbRef.of(2))
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .addFlag(Flag.WIZARD);
    MushObject thing = new MushObject().setName("Box").setDbRef(DbRef.of(3)).setOwner(DbRef.of(2));
    MushObject mortal =
        new MushObject()
            .setName("Mort")
            .setDbRef(DbRef.of(4))
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(4));
    db.add(wizard);
    db.add(thing);
    db.add(mortal);
    return new MushObject[] {wizard, thing, mortal};
  }

  @Test
  void ansiSubstFixMakesPercentCAColor() throws IOException {
    // production-verified
    assertEquals("%xrR%xn", eval("[translate(%crR%cn,p)]"));
    assertEquals("%xrR%xn", eval("[translate(%CrR%Cn,p)]"));
    assertEquals("%xhX%xn", eval("[translate(%chX%cn,p)]"));
    assertEquals("aqb", eval("[translate(a%cqb,p)]"));
    assertEquals("a", eval("[translate(a%c,p)]"));
    assertEquals("0", eval("[strlen(%cr)]"));
    assertEquals("A-B", eval("A%-B")); // the "moved to %-" never happened
    assertEquals("%c", eval("%%c"));
    use("");
    // vanilla's %c is the current command, which jmush doesn't model yet
    // vanilla: the current command line, empty outside a command
    assertEquals("AB", eval("A%cB"));
  }

  @Test
  void saveInvokerRecordsUfunCallers() throws IOException {
    MushObject[] objects = world();
    MushObject wizard = objects[0];
    MushObject box = objects[1];
    assertEquals("#0", evalAs(wizard, "%@")); // guess: C's zeroed mudstate
    wizard
        .setAttribute(BuiltinAttributes.VA, "I:%@")
        .setAttribute(BuiltinAttributes.VB, "before:%@ [objeval(#3,u(#3/VA))] after:%@");
    box.setAttribute(BuiltinAttributes.VA, "I:%@");
    // production-verified: the caller is the executor making the call, recorded before the
    // evaluation and never restored
    assertEquals("I:#2 #2", evalAs(wizard, "[u(me/VA)] %@"));
    assertEquals("I:#3 #3", evalAs(wizard, "[objeval(#3,u(#3/VA))] %@"));
    assertEquals("before:#2 I:#3 after:#3 #3", evalAs(wizard, "[u(me/VB)] %@"));
    // game-wide: the next command still sees it
    assertEquals("#3", evalAs(objects[2], "%@"));
    assertEquals("I:#2I:#3 #3", evalAs(wizard, "[u(me/VA)][objeval(#3,ulocal(#3/VA))] %@"));
    assertEquals("I:#2I:#3 #3", evalAs(wizard, "[u(me/VA)][objeval(#3,get_eval(#3/VA))] %@"));
    assertEquals("I:#2I:#3 #3", evalAs(wizard, "[u(me/VA)][objeval(#3,eval(#3,VA))] %@"));
    // these don't record it
    assertEquals("I:#2I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,map(#3/VA,a))] %@"));
    assertEquals("I:#2I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,obju(#3,#3/VA))] %@"));
    assertEquals("I:#2I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,udefault(#3/VA,x))] %@"));
    assertEquals("I:#2I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,edefault(#3/VA,x))] %@"));
    assertEquals("I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,u(#3/NOPE))] %@"));
    assertEquals("I:#2 #2", evalAs(wizard, "[u(me/VA)][objeval(#3,get_eval(#3/NOPE))] %@"));
  }

  @Test
  void withoutSaveInvokerPercentAtIsAnAt() throws IOException {
    use("");
    MushObject wizard = world()[0];
    wizard.setAttribute(BuiltinAttributes.VA, "I:%@");
    assertEquals("I:@ @", evalAs(wizard, "[u(me/VA)] %@"));
    assertEquals("#0", db.invoker().toString());
  }

  @Test
  void elockstrReadsAStoredKey() {
    MushObject wizard = world()[0];
    wizard.setAttribute(BuiltinAttributes.VA, "yes");
    assertEquals("1", evalAs(wizard, "elockstr(#3,#2,#2)"));
    assertEquals("0", evalAs(wizard, "elockstr(#3,#4,#2)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,!#2)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,#2|#4)"));
    assertEquals("0", evalAs(wizard, "elockstr(#3,#2,#2&#4)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#2,VA:y*)"));
    assertEquals("0", evalAs(wizard, "elockstr(#3,#2,VA:zzz*)"));
    // production-verified: names aren't stored-key syntax, so the key is TRUE_BOOLEXP
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,me)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,!me)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,*Wiz)"));
    assertEquals("1", evalAs(wizard, "elockstr(#3,#4,)"));
    assertEquals("1", evalAs(wizard, "elockstr(me,me,me&)"));
    assertEquals("#-1", evalAs(wizard, "elockstr(#1,#2,#2)")); // God isn't controlled
    assertEquals("1", evalAs(wizard, "elockstr(#3,nonsense,me)"));
    assertEquals("I don't see that here.", lastContext.command().notifications().get(0).message());
    assertEquals("0", evalAs(wizard, "elockstr(#3,nonsense,#2)")); // guess
    assertEquals("#-1 FUNCTION (ELOCKSTR) EXPECTS 3 ARGUMENTS", evalAs(wizard, "elockstr(me,me)"));
  }

  @Test
  void elockstrNeedsControl() {
    MushObject mortal = world()[2];
    assertEquals("#-1", evalAs(mortal, "elockstr(#3,#4,#4)"));
    assertEquals("1", evalAs(mortal, "elockstr(me,#4,#4)"));
  }

  @Test
  void objuFetchesAsTheCallerAndEvaluatesAsAnother() {
    MushObject[] objects = world();
    MushObject wizard = objects[0];
    MushObject mortal = objects[2];
    wizard
        .setAttribute(BuiltinAttributes.VB, "E:%# X:%! A:%0/%1 ME:[num(me)]")
        .setAttribute(BuiltinAttributes.VC, "[setq(0,changed)]done");
    assertEquals("E:#2 X:#2 A:a/b ME:#2", evalAs(wizard, "obju(me,me/VB,a,b)"));
    assertEquals("E:#2 X:#3 A:a/b ME:#3", evalAs(wizard, "obju(#3,me/VB,a,b)"));
    assertEquals("E:#2 X:#2 A:/ ME:#2", evalAs(wizard, "obju(#1,me/VB)")); // never as God
    // ulocal's registers
    assertEquals("done orig", evalAs(wizard, "[setq(0,orig)][obju(me,me/VC)] %q0"));
    assertEquals("done changed", evalAs(wizard, "[setq(0,orig)][u(me/VC)] %q0"));
    assertEquals("", evalAs(wizard, "obju(me,me/NOPE)"));
    assertEquals("", evalAs(wizard, "obju(me,me)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", evalAs(wizard, "obju(me)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", evalAs(wizard, "obju()"));
    // a mortal can't evaluate as someone else's object
    mortal.setAttribute(BuiltinAttributes.VB, "X:%!");
    assertEquals("X:#4", evalAs(mortal, "obju(#3,me/VB)"));
  }

  @Test
  void patchFunctionsDontExistWithTheirSwitchOff() throws IOException {
    use("");
    assertEquals("posall(abcabc,b)", eval("posall(abcabc,b)"));
    assertEquals("#-1 FUNCTION (posall) NOT FOUND", eval("[posall(abcabc,b)]"));
    assertEquals("#-1 FUNCTION (itersq) NOT FOUND", eval("[itersq(a b,##)]"));
    // only the patch switched on is there
    use("posall yes\n");
    assertEquals("1 4", eval("posall(abcabc,b)"));
    assertEquals("#-1 FUNCTION (itersq) NOT FOUND", eval("[itersq(a b,##)]"));
  }

  @Test
  void configShowsEverySwitch() {
    for (ProductionPatch patch : ProductionPatch.values()) {
      if (patch.switched()) {
        assertEquals("1", eval("config(" + patch.directive() + ")"), patch.directive());
      }
    }
    // COMSYS_BUG has production's own directive instead
    assertEquals("-1", eval("config(comsys_bug)"));
  }

  @Test
  void anAliasMayNameAPatchFunction() throws IOException {
    use("posall yes\nfunction_alias pa posall\n");
    assertEquals("1 4", eval("pa(abcabc,b)"));
    use("function_alias pa posall\n");
    assertEquals("pa(abcabc,b)", eval("pa(abcabc,b)"));
  }

  @Test
  void boolfixStopsAtTheDecidingArgument() throws IOException {
    assertEquals("0", eval("andbool(0,setq(0,x))%q0"));
    assertEquals("1x", eval("andbool(1,setr(0,x))%q0"));
    assertEquals("1", eval("orbool(1,setq(0,x))%q0"));
    assertEquals("0", eval("orbool(0,setq(0,))"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("andbool(1)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("orbool()"));
    // vanilla evaluates every argument
    use("");
    assertEquals("0x", eval("andbool(0,setq(0,x))%q0"));
    assertEquals("1x", eval("orbool(1,setq(0,x))%q0"));
  }

  @Test
  void anyof() {
    assertEquals("1", eval("anyof(0,0,3)"));
    assertEquals("0", eval("anyof(0,abc)"));
    assertEquals("0", eval("anyof(5,-1,7)"));
    assertEquals("1", eval("anyof(1.9,0)"));
    // production-verified
    assertEquals("1", eval("anyof(1)"));
    assertEquals("1", eval("anyof(1,2,3,4,5,6,7,8,9,10,11)"));
    assertEquals("0", eval("anyof()"));
  }

  @Test
  void strspnAndStrnspn() {
    assertEquals("2", eval("strspn(xy,abxyz)"));
    assertEquals("-1", eval("strspn(XY,abxyz)")); // case-sensitive
    assertEquals("3", eval("strspn(xy,abxyz,3)"));
    assertEquals("-1", eval("strspn(xy,abxyz,4)"));
    assertEquals("2", eval("strnspn(ab,abxyz)"));
    assertEquals("-1", eval("strnspn(abc,cab)"));
    assertEquals("0", eval("strnspn(,abc)"));
    assertEquals("-1", eval("strspn(,abc)"));
  }

  @Test
  void posall() {
    assertEquals("0 3", eval("posall(abcabc,abc)"));
    assertEquals("0", eval("posall(aaa,aa)")); // production-verified: no overlaps
    assertEquals("1 4", eval("posall(abcabc,b,-5)"));
    assertEquals("4", eval("posall(abcabc,b,2)"));
    assertEquals("3", eval("posall(abcabc,abc,1)"));
    assertEquals("", eval("posall(abc,x)"));
    assertEquals("", eval("posall(abc,)"));
  }

  @Test
  void matchdelim() {
    assertEquals("1 7", eval("matchdelim(a\\(b\\(c\\)d\\)e\\),\\(,\\))"));
    assertEquals("1 5", eval("matchdelim(x\\(<a>\\),<\\(,>\\))"));
    assertEquals("1 3", eval("matchdelim(x\\(a\\),<\\(,>\\))"));
    // production-verified
    assertEquals("#-1 #-1", eval("matchdelim(abc,<,>)"));
    assertEquals("3 #-1", eval("matchdelim(a<b,<,>)"));
    assertEquals("5 #-1", eval("matchdelim(a<bcd,<,>,0)"));
    assertEquals("2 4", eval("matchdelim(<a<b>,<,>)")); // an unclosed opener is skipped
    assertEquals("1 6", eval("matchdelim(x<a\\\\>b>,<,>)"));
    assertEquals("#-1|#-1", eval("matchdelim(abc,<,>,0,|)"));
    assertEquals("#-1 DELIMITER STRINGS MUST BE SAME LENGTH", eval("matchdelim(<a>,<x,>)"));
    assertEquals(
        "#-1 FUNCTION (MATCHDELIM) EXPECTS FROM 3 TO 5 ARGUMENTS", eval("matchdelim(a,b)"));
    assertEquals(
        "#-1 FUNCTION (MATCHDELIM) EXPECTS FROM 3 TO 5 ARGUMENTS", eval("matchdelim(a,<,>,0, ,x)"));
    assertEquals("4 6", eval("matchdelim(<a> <b>,<,>,1)"));
    assertEquals("0|2", eval("matchdelim(<a>,<,>,0,|)"));
    // escaped delimiters don't count
    assertEquals("0 4", eval("matchdelim(<\\\\>a>,<,>)"));
  }

  @Test
  void itersqHasNoOutputSeparator() {
    assertEquals("<a><b><c>", eval("itersq(a b c,<##>)"));
    // a lazy function's escapes go before it evaluates its arguments, as iter()'s do
    assertEquals("abc", eval("itersq(a b c,\\[##\\])"));
    assertEquals("12", eval("itersq(x|y,#@,|)"));
  }

  @Test
  void invokctrAndRecurctr() {
    assertEquals("1", eval("invokctr()"));
    assertEquals("3", eval("[setq(0,1)][setq(1,1)][invokctr()]"));
    assertEquals("1", eval("recurctr()"));
    // arguments are evaluated before their function is entered
    assertEquals("1", eval("add(0,add(0,recurctr()))"));
    god.setAttribute(BuiltinAttributes.VA, "[recurctr()]");
    assertEquals("2", eval("u(me/VA)"));
  }

  @Test
  void lattrlimitSlicesLattr() {
    god.setAttribute(BuiltinAttributes.VA, "a")
        .setAttribute(BuiltinAttributes.VB, "b")
        .setAttribute(BuiltinAttributes.VC, "c")
        .setAttribute(BuiltinAttributes.VD, "d");
    assertEquals("VA VB VC VD", eval("lattr(me)"));
    assertEquals("VA VB VC VD", eval("lattrlimit(me,0)"));
    assertEquals("VB VC", eval("lattrlimit(me,1,2)"));
    assertEquals("VC VD", eval("lattrlimit(me,2)"));
    assertEquals("VC VD", eval("lattrlimit(me,2,0)"));
    assertEquals("VA", eval("lattrlimit(me,-3,1)"));
    assertEquals("", eval("lattrlimit(me,0,-1)")); // production-verified
    assertEquals("", eval("lattrlimit(me,4)"));
    assertEquals("VC", eval("lattrlimit(me/V[CD],0,1)".replace("[CD]", "C*")));
    assertEquals("#-1 NO MATCH", eval("lattrlimit(#99,0)"));
  }

  @Test
  void cryptIsUnixCrypt() {
    assertEquals("abgOeLfPimXQo", eval("crypt(test,ab)"));
    assertEquals("$1$saltsalt$tTWg0JeO/sYmHvtKmZE8c.", eval("crypt(test,$1$saltsalt)"));
    // production-verified (its crypt is libxcrypt's)
    assertEquals("*0", eval("crypt(test,!!)"));
    assertEquals("*1", eval("crypt(test,*0)"));
    assertEquals("#-1 SALT MUST BE TWO CHARACTERS", eval("crypt(test,)"));
    assertEquals("#-1 SALT MUST BE TWO CHARACTERS", eval("crypt(test,a)"));
    assertEquals(eval("crypt(test,ab)"), eval("crypt(test,abc)")); // DES reads two characters
  }
}
