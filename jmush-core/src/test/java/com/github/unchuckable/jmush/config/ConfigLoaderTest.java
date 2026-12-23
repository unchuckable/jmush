package com.github.unchuckable.jmush.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.MushConfig.Diagnostic.Kind;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigLoaderTest {

  @TempDir Path dir;

  private MushConfig load(String main, String... includes) throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), main);
    for (int i = 0; i + 1 < includes.length; i += 2) {
      Files.writeString(dir.resolve(includes[i]), includes[i + 1]);
    }
    return ConfigLoader.load(dir.resolve("netmush.conf"));
  }

  private static List<MushConfig.Diagnostic> of(MushConfig config, Kind kind) {
    return config.diagnostics().stream().filter(d -> d.kind() == kind).toList();
  }

  @Test
  void defaultsAreCs() {
    MushConfig config = MushConfig.defaults();
    assertFalse(config.readRemoteName());
    assertTrue(config.publicFlags());
    assertEquals(2500, config.functionInvocationLimit());
    assertEquals(50, config.functionRecursionLimit());
    assertEquals(10, config.parentRecursionLimit());
  }

  @Test
  void parsesValuesCommentsAndIncludesWithSources() throws IOException {
    MushConfig config =
        load(
            "# comment\nread_remote_name   yes   # trailing comment\ninclude more.conf\n",
            "more.conf",
            "function_invocation_limit 100\npublic_flags no\n");
    assertTrue(config.readRemoteName());
    assertFalse(config.publicFlags());
    assertEquals(100, config.functionInvocationLimit());
    assertEquals("netmush.conf:2", config.sourceOf("read_remote_name").orElseThrow().toString());
    assertEquals(
        "more.conf:1", config.sourceOf("function_invocation_limit").orElseThrow().toString());
  }

  @Test
  void booleansAcceptPrefixesAndReadAnythingElseAsFalse() throws IOException {
    assertTrue(load("read_remote_name y\n").readRemoteName());
    assertTrue(load("read_remote_name TRUE\n").readRemoteName());
    MushConfig bogus = load("read_remote_name maybe\n");
    assertFalse(bogus.readRemoteName());
    assertEquals(1, of(bogus, Kind.INVALID_VALUE).size());
  }

  @Test
  void integersTakeALeadingNumberOrStayUnchanged() throws IOException {
    assertEquals(77, load("function_recursion_limit 77abc\n").functionRecursionLimit());
    MushConfig bogus = load("function_recursion_limit lots\n");
    assertEquals(50, bogus.functionRecursionLimit());
    assertEquals(1, of(bogus, Kind.INVALID_VALUE).size());
  }

  @Test
  void classifiesUnknownAndNotYetHonoredDirectives() throws IOException {
    MushConfig config = load("lag_maximum 5\nreed_remote_name yes\nRead_remote_name yes\n");
    assertEquals("5", config.unhonoredValues().get("lag_maximum"));
    assertEquals(1, of(config, Kind.NOT_HONORED).size());
    // directive names are case-sensitive, as in C's cf_set
    assertEquals(2, of(config, Kind.UNKNOWN_DIRECTIVE).size());
    assertFalse(config.readRemoteName());
  }

  @Test
  void aliasesFirstDefinitionWinsAndCaseIsNormalized() throws IOException {
    MushConfig config =
        load(
            "flag_alias HALT halted\nflag_alias halt dark\nattr_alias describe desc\nfunction_alias ufun=u\n");
    assertEquals("halted", config.flagAliases().get("halt"));
    assertEquals(1, of(config, Kind.ALIAS_PROBLEM).size());
    assertEquals("DESC", config.attributeAliases().get("DESCRIBE"));
    assertEquals("u", config.functionAliases().get("ufun"));
  }

  @Test
  void missingIncludeIsReported() throws IOException {
    MushConfig config = load("include nowhere.conf\n");
    assertEquals(1, of(config, Kind.INCLUDE_FAILED).size());
  }

  @Test
  void catalogKnowsCDirectivesWithDescriptions() {
    ConfigDirective directive = ConfigDirectives.byName("read_remote_desc").orElseThrow();
    assertEquals(ConfigDirective.Handler.BOOL, directive.handler());
    assertEquals("0", directive.cDefault());
    assertTrue(directive.description().startsWith("@Desc is public"));
    assertTrue(ConfigDirectives.all().size() > 200);
  }

  @Test
  void integersWrapLikeSscanfOn64BitGlibc() throws IOException {
    // oracle-verified with @admin: (int) strtol, which saturates at the long range
    assertEquals(2, load("stack_limit 4294967298\n").stackLimit());
    assertEquals(-1, load("stack_limit 99999999999999999999\n").stackLimit());
    assertEquals(0, load("stack_limit -99999999999999999999\n").stackLimit());
    assertEquals(12, load("stack_limit   12abc\n").stackLimit());
    assertEquals(50, load("stack_limit +\n").stackLimit());
  }

  @Test
  void intCapsRefuseValuesOverTheLimit() throws IOException {
    // site_chars is capped at MBUF_SIZE - 2 (conftable's extra), compared after atoi's wrap
    assertEquals(398, ConfigDirectives.byName("site_chars").orElseThrow().limit());
    MushConfig over = load("site_chars 500\n");
    assertEquals("25", over.display("site_chars").value());
    assertEquals(1, of(over, Kind.INVALID_VALUE).size());
    assertEquals("2", load("site_chars 4294967298\n").display("site_chars").value());
  }

  @Test
  void stringsAreCutToTheirBuffer() throws IOException {
    String seventy = "abcdefghij".repeat(7);
    MushConfig config = load("mud_name " + seventy + "\nmoney_name_plural " + seventy + "\n");
    assertEquals(seventy.substring(0, 63), config.mudName());
    assertEquals(seventy.substring(0, 63), config.display("money_name_plural").value());
    assertEquals(2, of(config, Kind.INVALID_VALUE).size());
  }

  @Test
  void subsystemSwitchesReadZeroUntilTheirModuleClaimsThem() throws IOException {
    MushConfig config = load("have_comsys 1\n");
    assertEquals("0", config.display("have_comsys").value());
    assertEquals("0", config.display("have_mailer").value());
    assertEquals("1", config.claim("have_comsys", "", ""));
    assertEquals("1", config.display("have_comsys").value());
    assertEquals("0", load("have_comsys 0\n").claim("have_comsys", "", ""));
  }

  @Test
  void displayShowsHonoredFileAndDefaultValues() throws IOException {
    MushConfig config =
        load("read_remote_name yes\nidle_timeout 99\nlag_check 1\nmud_name Test MUSH\n");
    assertEquals("1", config.display("read_remote_name").value());
    assertEquals("0", config.display("READ_REMOTE_DESC").value());
    assertEquals("2500", config.display("function_invocation_limit").value());
    assertEquals("Test MUSH", config.display("mud_name").value());
    assertEquals("99", config.display("idle_timeout").value()); // not honored: the file's value
    assertEquals("0", config.display("lag_check").value()); // cf_const can't be changed
    assertEquals("pennies", config.display("money_name_plural").value()); // C's default
    assertNull(config.display("access").value()); // not a displayable kind
    assertNull(config.display("no_such_directive"));
  }

  @Test
  void honoredDefaultsAreCatalogDefaults() {
    for (Map.Entry<String, String> entry : MushConfig.honoredDefaults().entrySet()) {
      ConfigDirective directive = ConfigDirectives.byName(entry.getKey()).orElse(null);
      if (directive == null) {
        // jmush's own; every other row is C's
        assertTrue(
            Set.of(
                    "text_mode",
                    "isolated_registers",
                    "http_listen",
                    "module_directory",
                    "snapshot_database",
                    "relay_listen",
                    "relay_secret_file",
                    "comsys_bug",
                    "newbie_channel",
                    "newbie_calias",
                    "movehook_before",
                    "movehook_after")
                .contains(entry.getKey()));
        continue;
      }
      String expected =
          directive.handler() == ConfigDirective.Handler.STRING
              ? directive.cDefault().replace("\"", "")
              : directive.cDefault().equals("NOTHING")
                  ? "-1"
                  : Integer.toString(CNumbers.atoi(directive.cDefault()));
      assertEquals(expected, entry.getValue(), entry.getKey());
    }
  }

  @Test
  void textModeAcceptsOnlyCompatibleForNow() throws IOException {
    MushConfig compatible = load("text_mode Compatible\n");
    assertEquals(TextMode.COMPATIBLE, compatible.textMode());
    assertTrue(compatible.diagnostics().isEmpty());
    assertTrue(compatible.sourceOf("text_mode").isPresent());
    assertEquals(1, of(load("text_mode unicode\n"), Kind.INVALID_VALUE).size());
    MushConfig bogus = load("text_mode ebcdic\n");
    assertEquals(TextMode.COMPATIBLE, bogus.textMode());
    assertEquals(1, of(bogus, Kind.INVALID_VALUE).size());
    assertTrue(bogus.describe().contains("text_mode = compatible"));
  }

  @Test
  void productionPatchSwitchesAreJmushBooleans() throws IOException {
    assertFalse(MushConfig.defaults().fixAnsi());
    MushConfig on = load("fix_ansi yes\n");
    assertTrue(on.fixAnsi());
    assertTrue(on.diagnostics().isEmpty()); // not an unknown directive, though C has none
    assertTrue(on.sourceOf("fix_ansi").isPresent());
    assertTrue(on.describe().contains("fix_ansi = true"));
    assertTrue(MushConfig.defaults().describe().contains("fix_ansi = false"));
    // config() knows only C's directives, as neither C build has this one
    assertEquals("1", on.display("fix_ansi").value());
    assertEquals("0", MushConfig.defaults().display("FIX_ANSI").value());
    assertNull(on.display("text_mode")); // no C build has it
    MushConfig bogus = load("fix_ansi maybe\n");
    assertFalse(bogus.fixAnsi());
    assertEquals(1, of(bogus, Kind.INVALID_VALUE).size());
  }

  @Test
  void aliasNeedsTwoTokens() throws IOException {
    MushConfig config = load("flag_alias lonely\n");
    assertTrue(config.flagAliases().isEmpty());
    assertEquals(1, of(config, Kind.INVALID_VALUE).size());
  }

  @Test
  void lastLineWithoutNewlineIsIgnoredLikeC() throws IOException {
    MushConfig config = load("public_flags no\nread_remote_name yes");
    assertFalse(config.publicFlags());
    assertFalse(config.readRemoteName());
    assertEquals(1, of(config, Kind.IGNORED_LINE).size());
    assertTrue(of(load("public_flags no\n# just a comment"), Kind.IGNORED_LINE).isEmpty());
  }

  @Test
  void linesAreFgetsChunks() throws IOException {
    // fgets reads 7999 characters at a time: the rest of a long line is a line of its own
    assertTrue(load("#" + " ".repeat(7998) + "read_remote_name yes\n").readRemoteName());
    // only \n ends a line; \r is trailing white space
    assertTrue(load("read_remote_name yes\r\n").readRemoteName());
    // a NUL ends the line's text
    assertTrue(load("read_remote_name yes\0no\n").readRemoteName());
  }

  @Test
  void includeCyclesAreRefused() throws IOException {
    MushConfig self =
        Assertions.assertTimeoutPreemptively(
            Duration.ofSeconds(5),
            () -> load("include netmush.conf\ninclude netmush.conf\ninclude netmush.conf\n"));
    assertEquals(3, of(self, Kind.INCLUDE_FAILED).size());
    MushConfig mutual =
        load("include a.conf\n", "a.conf", "public_flags no\ninclude netmush.conf\n");
    assertFalse(mutual.publicFlags());
    assertEquals(1, of(mutual, Kind.INCLUDE_FAILED).size());
  }

  @Test
  void includeNestingAndTotalAreCapped() throws IOException {
    String[] files = new String[40];
    for (int i = 0; i < 20; i++) {
      files[2 * i] = "f" + i + ".conf";
      files[2 * i + 1] = "include f" + (i + 1) + ".conf\n";
    }
    MushConfig deep = load("include f0.conf\n", files);
    assertEquals(1, of(deep, Kind.INCLUDE_FAILED).size());
    assertTrue(of(deep, Kind.INCLUDE_FAILED).get(0).detail().contains("too deep"));

    // each level includes the next twice: 2^15 includes without the total cap
    for (int i = 0; i < 20; i++) {
      files[2 * i + 1] = "include f" + (i + 1) + ".conf\ninclude f" + (i + 1) + ".conf\n";
    }
    MushConfig wide =
        Assertions.assertTimeoutPreemptively(
            Duration.ofSeconds(5), () -> load("include f0.conf\n", files));
    assertTrue(
        of(wide, Kind.INCLUDE_FAILED).stream().anyMatch(d -> d.detail().contains("more than")));
  }

  @Test
  void unreadablePathsAreReportedNotThrown() {
    MushConfig root = ConfigLoader.load(Path.of("/"));
    assertEquals(1, of(root, Kind.INCLUDE_FAILED).size());
  }

  @Test
  void aliasDiagnosticsAreReportedOnce() throws IOException {
    MushConfig config =
        load("function_alias nosuch=nofunction\nflag_alias nosuch=noflag\nattr_alias x=noattr\n");
    TestParsers.BUILTINS.forConfig(config);
    new Database(config);
    int once = config.diagnostics().size();
    TestParsers.BUILTINS.forConfig(config);
    new Database(config);
    new Database(config);
    assertEquals(once, config.diagnostics().size());
    assertEquals(3, of(config, Kind.ALIAS_PROBLEM).size());
  }

  @Test
  void moduleLinesAreKeptInOrderAndDuplicatesReported() throws IOException {
    MushConfig config = load("module comsys\nmodule bboard\nmodule comsys\nmodule two words\n");
    assertEquals(List.of("comsys", "bboard"), config.modules());
    assertEquals(1, of(config, Kind.MODULE_PROBLEM).size());
    assertEquals(1, of(config, Kind.INVALID_VALUE).size());
    assertTrue(config.moduleSource("bboard").isPresent());
    assertEquals("modules", config.moduleDirectory());
  }

  @Test
  void aClaimedDirectiveIsNoLongerReportedAndReadsByCsRules() throws IOException {
    MushConfig config = load("public_channel Chat\nbb_size 12\n");
    assertEquals(1, of(config, Kind.NOT_HONORED).size());
    assertEquals(1, of(config, Kind.UNKNOWN_DIRECTIVE).size());
    assertEquals("Chat", config.claim("public_channel", "", ""));
    assertEquals("g", config.claim("guests_calias", "", "")); // C's default
    assertEquals("12", config.claim("bb_size", "10", "board size"));
    assertEquals("x", config.claim("bb_other", "x", ""));
    assertEquals(0, of(config, Kind.NOT_HONORED).size());
    assertEquals(0, of(config, Kind.UNKNOWN_DIRECTIVE).size());
    assertTrue(config.describe().contains("bb_size (a module's)"));
  }
}
