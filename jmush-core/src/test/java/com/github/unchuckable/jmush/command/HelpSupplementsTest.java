package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.HelpChecks;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Help from the core, the patches and the modules, merged into the game's help files. */
class HelpSupplementsTest {

  @TempDir Path dir;

  /** A module whose help is {@code text}. */
  private record Documented(String name, String text) implements MushModule {
    @Override
    public void install(ModuleContext context) {}

    @Override
    public String help(String command) {
      return command.equals("help") ? text : null;
    }
  }

  private HelpFiles load(String conf, String help, MushModule... modules) throws IOException {
    Files.createDirectories(dir.resolve("text"));
    Files.writeString(dir.resolve("text/help.txt"), help);
    MushConfig config = TestGames.config(dir, conf);
    Modules installed = Modules.install(config, new Database(config), List.of(modules));
    return HelpFiles.load(config, dir, HelpSupplements.of(config, installed));
  }

  private static List<String> show(HelpFile file, String topic) {
    return file.lines(file.position(topic));
  }

  @Test
  void theFilesOwnTopicsWinButNotTheirPrefixes() {
    HelpFile own = HelpFile.of("& luatic\nmad\n& Dice\nmine");
    HelpFile file = own.with(List.of("stray\n& lua\nscript\n& dice\ntheirs\n", "& LUA\nlate\n"));
    // "lua" was only a prefix of the file's topic: the new topic takes it, not the shorter ones
    assertEquals(List.of("script"), show(file, "lua"));
    assertEquals(List.of("mad"), show(file, "lu"));
    assertEquals(List.of("mad"), show(file, "luat"));
    // and nothing before a supplement's first topic is added to the file's last one
    assertEquals(List.of("mine"), show(file, "dice"));
    assertEquals(List.of("dice", "lua", "luatic"), file.matching("*"));
    assertEquals(List.of("mad"), show(own, "lua"));
  }

  @Test
  void aTopicTheFileHasButHidesStaysTheFiles() {
    // as in C, "ab" is taken as a prefix of the earlier "abc"
    HelpFile file = HelpFile.of("& abc\nfirst\n& ab\nsecond\n").with(List.of("& ab\nnew\n"));
    assertEquals(List.of("first"), show(file, "ab"));
  }

  @Test
  void aModulesHelpIsThereWhileItRuns() throws IOException {
    MushModule dice = new Documented("dice", "& Dice rolling\nroll\n& roll()\nfunction\n");
    HelpFile file = load("", "& help\nx\n& @mail\ny\n", dice, new Documented("mail", null)).file(0);
    assertEquals(List.of("function"), show(file, "roll()"));
    List<String> modules = show(file, "modules");
    assertTrue(modules.contains("    dice           see 'help dice rolling'"), modules::toString);
    // without help of its own, the game's topic of its name
    assertTrue(modules.contains("    mail           see 'help @mail'"), modules::toString);

    HelpFile without = load("", "& help\nx\n").file(0);
    assertEquals(-1, without.position("roll()"));
    assertEquals("  This game runs no modules.", show(without, "modules").get(0));
  }

  @Test
  void aPatchsHelpIsThereWhileItIsOn() throws IOException {
    HelpFile on = load("posall yes\n", "& help\nx\n").file(0);
    assertTrue(show(on, "posall()").get(0).contains("posall(<target>"));
    assertTrue(show(on, "patches").contains("    posall()"));
    HelpFile off = load("", "& help\nx\n").file(0);
    assertEquals(-1, off.position("posall()"));
  }

  @Test
  void reloadingKeepsTheSupplementsAndOtherFilesHaveNone() throws IOException {
    Files.createDirectories(dir.resolve("text"));
    Files.writeString(dir.resolve("text/news.txt"), "& help\nnews\n");
    HelpFiles files = load("raw_helpfile news text/news\n", "& help\nx\n");
    assertEquals(List.of("help"), files.file(2).topics());
    // there is no wizhelp.txt here: jmush's own topics are
    assertTrue(files.file(1).topics().contains("relay"));
    Files.writeString(dir.resolve("text/help.txt"), "& help\nnew\n");
    HelpFile reloaded = files.reload().file(0);
    assertEquals(List.of("new"), show(reloaded, "help"));
    assertTrue(reloaded.topics().contains("jmush"));
  }

  @Test
  void theCoresAndThePatchesTextsAreWellFormed() throws IOException {
    for (String command : List.of("help", "wizhelp")) {
      HelpChecks.assertWellFormed(command, HelpSupplements.resource("help/" + command + ".txt"));
      for (ProductionPatch patch : ProductionPatch.values()) {
        String text = HelpSupplements.patchHelp(patch, command);
        if (text != null) {
          HelpChecks.assertWellFormed(command, text);
        }
      }
    }
  }

  @Test
  void everyPatchAndEachOfItsFunctionsHasHelp() throws IOException {
    for (ProductionPatch patch : ProductionPatch.values()) {
      if (patch != ProductionPatch.BOOLFIX) { // TinyMUSH's help already says what it does
        assertTrue(
            HelpSupplements.patchHelp(patch, "help") != null
                || HelpSupplements.patchHelp(patch, "wizhelp") != null,
            "no help for " + patch);
      }
    }
    for (Class<?> provider : BuiltinFunctions.providers()) {
      for (Method method : provider.getDeclaredMethods()) {
        MushFunction function = method.getAnnotation(MushFunction.class);
        if (function == null
            || function.patch().length == 0
            || function.patch()[0] == ProductionPatch.BOOLFIX) {
          continue;
        }
        String text = HelpSupplements.patchHelp(function.patch()[0], "help");
        assertNotNull(text, function.name());
        assertTrue(HelpFile.of(text).topics().contains(function.name() + "()"), function.name());
      }
    }
  }
}
