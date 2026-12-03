package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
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
            .map(p -> p.directive() + " yes\n")
            .collect(Collectors.joining()));
  }

  private void use(String conf) throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), conf);
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    db = new Database(config);
    parser = new MushcodeParser(TestParsers.BUILTINS.forConfig(config));
    god = new MushObject().setName("God").setDbRef(DbRef.of(1));
    db.add(god);
  }

  private String eval(String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).database(db).player(god).build();
    return parser.parse(code).evaluateExpression(ctx).asString();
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
      assertEquals("1", eval("config(" + patch.directive() + ")"), patch.directive());
    }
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
    assertEquals("[a][b][c]", eval("itersq(a b c,\\[##\\])"));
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
