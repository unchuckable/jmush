package com.github.unchuckable.jmush.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.MushConfig.Diagnostic.Kind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
    MushConfig config = load("space_compress no\nreed_remote_name yes\nRead_remote_name yes\n");
    assertEquals("no", config.unhonoredValues().get("space_compress"));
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
    assertEquals("cf_bool", directive.handler());
    assertEquals("0", directive.cDefault());
    assertTrue(directive.description().startsWith("@Desc is public"));
    assertTrue(ConfigDirectives.all().size() > 200);
  }
}
