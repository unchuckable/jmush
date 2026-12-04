package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link Ansi}'s helpers, and {@code ansi_colors} off -- which the oracle (where it's on) can't
 * show. The on behavior is oracle-verified in {@code ansi.json}.
 */
class AnsiTest {

  @TempDir Path dir;

  @Test
  void stripRemovesSequencesUpToTheirLetter() {
    assertEquals("redplain", Ansi.strip("\033[31mred\033[0mplain"));
    // an escape runs to the next C-locale letter, whatever is in between
    assertEquals("ab", Ansi.strip("a\033[1;2;3xb"));
    assertEquals("a", Ansi.strip("a\033[31"));
    assertEquals("é", Ansi.strip("\033[é1mé"));
    assertEquals(3, Ansi.visibleLength("\033[31mred\033[0m"));
    assertEquals(1, Ansi.visibleLength("a\033[31"));
  }

  @Test
  void letterForInvertsTheSgrNumbers() {
    assertEquals('n', Ansi.letterFor(0));
    assertEquals('h', Ansi.letterFor(1));
    assertEquals('x', Ansi.letterFor(30));
    assertEquals('W', Ansi.letterFor(47));
    assertEquals(0, Ansi.letterFor(2));
    assertEquals(0, Ansi.letterFor(-1));
    assertEquals(0, Ansi.letterFor(48));
    assertEquals(Ansi.CSI + "31m", Ansi.sequence('r'));
  }

  @Test
  void truncateCountsPlainRunsAcrossCodes() {
    assertEquals("ab\033[31mc\033[0m", Ansi.truncate("ab\033[31mcdef", 3));
    assertEquals("a\033[31m\033[32mbc\033[0m", Ansi.truncate("a\033[31m\033[32mbcd", 3));
    assertEquals("", Ansi.truncate("abc\033[31m", 0));
  }

  @Test
  void writerClosesAnOpenColorOnly() {
    AnsiWriter open = new AnsiWriter(16);
    open.appendCoded("a\033[31mb");
    assertFalse(open.lastCodeWasReset());
    assertEquals("a\033[31mb" + Ansi.NORMAL, open.finish());
    AnsiWriter closed = new AnsiWriter(16);
    closed.appendCoded("\033[31mb" + Ansi.NORMAL);
    assertEquals("\033[31mb" + Ansi.NORMAL, closed.finish());
  }

  @Test
  void textWithoutEscapesIsReturnedAsIs() {
    String plain = "plain text";
    assertSame(plain, Ansi.strip(plain));
    assertEquals(plain.length(), Ansi.visibleLength(plain));
  }

  @Test
  void tablesMatchC() {
    assertEquals("\033[31m", Ansi.sequence('r'));
    assertEquals("\033[41m", Ansi.sequence('R'));
    assertEquals("0", Ansi.number('n'));
    assertNull(Ansi.sequence('a'));
    assertNull(Ansi.number('é'));
  }

  @Test
  void ansiColorsOffEmitsNoCodes() throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), "ansi_colors no\n");
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    assertFalse(config.ansiColors());
    Database db = new Database(config);
    MushObject god = new MushObject().setName("God").setDbRef(DbRef.of(1));
    // %x skips its letter, known or not, and nothing is left open to reset
    assertEquals("abc", eval(db, god, "a%xrb%xzc"));
    assertEquals("x", eval(db, god, "x%X"));
    assertEquals("#-1 FUNCTION (bad) NOT FOUND", eval(db, god, "[%xrbad(1)]"));
    // ansi() is just its text
    assertEquals("foo", eval(db, god, "ansi(rh,foo)"));
    assertEquals("foo", eval(db, god, "ansi(z,foo)"));
    // so a %x in a function name no longer gets in the way
    assertEquals("1", eval(db, god, "%xrabs(-1)"));
  }

  @Test
  void cuttingRulesDifferFromStripping() {
    // a code runs to the next m for the cutting functions, to the next letter for strip_ansi
    String odd = "\033[1zabmcd";
    assertEquals(4, Ansi.sequenceEnd(odd, 0));
    assertEquals(7, Ansi.codeEnd(odd, 0));
    assertEquals(4, Ansi.codeEnd("\033[31", 0));
    assertEquals("\033[1zabmc\033[0m", Ansi.copyVisible(odd, 1, 0, 1, true));
    assertEquals("\033[1zab\033[0m", Ansi.truncate(odd, 2));
    // no reset after a reset
    assertEquals("\033[31ma\033[0mb", Ansi.copyVisible("\033[31ma\033[0mbc", 2, 0, 2, true));
  }

  @Test
  void fixAnsiRestartsColorsAfterNestedResets() throws IOException {
    Database db = database("fix_ansi yes\n");
    MushObject god = god();
    String green = "\033[1;32m";
    String yellow = "\033[1;33m";
    String red = "\033[1;31m";
    String n = Ansi.NORMAL;
    // denver-functions.txt's example: the second "green" stays green
    assertEquals(
        green + "green " + yellow + "yellow" + n + green + " green" + n,
        eval(db, god, "[ansi(hg,green [ansi(hy,yellow)] green)]"));
    // any depth: each level restarts its own colors after the resets inside it
    assertEquals(
        green + "a " + yellow + "b " + red + "c" + n + green + yellow + " b" + n + green + " a" + n,
        eval(db, god, "[ansi(hg,a [ansi(hy,b [ansi(hr,c)] b)] a)]"));
    // a %xn inside snaps back to ansi()'s colors too
    assertEquals("\033[31ma" + n + "\033[31mb" + n, eval(db, god, "ansi(r,a%xnb)"));
    // text without resets, and ansi() without codes, are as in vanilla
    assertEquals("\033[31mab" + n, eval(db, god, "ansi(r,ab)"));
    assertEquals("a" + n + "b" + n, eval(db, god, "ansi(z,a%xnb)"));
  }

  @Test
  void configShowsFixAnsi() throws IOException {
    assertEquals("1", eval(database("fix_ansi yes\n"), god(), "config(fix_ansi)"));
    assertEquals("0", eval(database(""), god(), "config(FIX_ANSI)"));
    assertEquals("#-1 NO MATCH", eval(database(""), god(), "config(text_mode)"));
  }

  @Test
  void fixAnsiIsOffByDefault() throws IOException {
    assertFalse(MushConfig.defaults().fixAnsi());
    Database db = database("fix_ansi no\n");
    assertEquals(
        "\033[1;32mgreen \033[1;33myellow\033[0m green\033[0m",
        eval(db, god(), "[ansi(hg,green [ansi(hy,yellow)] green)]"));
  }

  @Test
  void fixAnsiDoesNothingWithAnsiColorsOff() throws IOException {
    Database db = database("fix_ansi yes\nansi_colors no\n");
    assertEquals("green yellow green", eval(db, god(), "[ansi(hg,green [ansi(hy,yellow)] green)]"));
  }

  @Test
  void fixAnsiKeepsTheLbufLimitAndTheFinalReset() throws IOException {
    Database db = database("fix_ansi yes\n");
    // 799 nested resets, each followed by the outer codes again: far more than fits
    String result = eval(db, god(), "ansi(r,repeat(ansi(g,x),799))");
    assertEquals(Lbuf.MAX_LENGTH, result.length());
    assertTrue(result.endsWith(Ansi.NORMAL));
    assertTrue(result.startsWith("\033[31m\033[32mx\033[0m\033[31m\033[32mx"));
  }

  private Database database(String conf) throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), conf);
    return new Database(ConfigLoader.load(dir.resolve("netmush.conf")));
  }

  private static MushObject god() {
    return new MushObject().setName("God").setDbRef(DbRef.of(1));
  }

  private static String eval(Database db, MushObject player, String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(player).build();
    return TestParsers.PARSER.parse(code).evaluateExpression(ctx).asString();
  }
}
