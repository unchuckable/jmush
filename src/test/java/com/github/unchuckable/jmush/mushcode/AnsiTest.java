package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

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

  private static String eval(Database db, MushObject player, String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(player).build();
    return TestParsers.PARSER.parse(code).evaluateExpression(ctx).asString();
  }
}
