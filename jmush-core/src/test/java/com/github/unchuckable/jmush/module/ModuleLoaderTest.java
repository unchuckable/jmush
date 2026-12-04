package com.github.unchuckable.jmush.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.MushConfig.Diagnostic.Kind;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link ModuleLoader}, {@link Modules} and {@link Game}'s assembly with modules. */
class ModuleLoaderTest {

  @TempDir Path dir;

  private MushConfig config(String text) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, text);
    return ConfigLoader.load(file);
  }

  private static Game game(MushConfig config, Path gameDirectory) {
    Database db = new Database(config);
    Players.makeMinimal(db);
    return Game.assemble(db, ModuleLoader.enabled(config, gameDirectory));
  }

  /** What #1 is told when it types {@code line}. */
  private static List<String> type(Game game, String line) {
    MushObject wizard = game.database().get(1);
    ExecutionContext ctx = game.processor().typed(wizard, line);
    List<String> told = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      told.add(n.message());
    }
    return told;
  }

  private static List<Kind> kinds(MushConfig config, String directive) {
    return config.diagnostics().stream()
        .filter(d -> d.directive().equals(directive))
        .map(MushConfig.Diagnostic::kind)
        .toList();
  }

  @Test
  void aModuleOnTheClassPathAddsFunctionsCommandsAndLineHandlers() throws IOException {
    Game game = game(config("module echo\necho_greeting howdy\npublic_channel Chat\n"), dir);
    assertEquals(
        List.of("echo"), game.modules().installed().stream().map(MushModule::name).toList());
    assertEquals(List.of("howdy"), type(game, "think echofn()"));
    assertEquals(List.of("echo: 3"), type(game, "@echo [add(1,2)]"));
    assertEquals(List.of("line: x"), type(game, "=x"));
    // claimed directives are no longer unknown or unhonored
    assertEquals(List.of(), kinds(game.config(), "echo_greeting"));
    assertEquals(List.of(), kinds(game.config(), "public_channel"));
  }

  @Test
  void withoutItsModuleLineNothingIsAdded() throws IOException {
    Game game = game(config("echo_greeting howdy\n"), dir);
    assertTrue(game.modules().installed().isEmpty());
    assertEquals(List.of("echofn()"), type(game, "think echofn()"));
    assertEquals(List.of(Kind.UNKNOWN_DIRECTIVE), kinds(game.config(), "echo_greeting"));
  }

  @Test
  void anUnknownModuleIsReported() throws IOException {
    MushConfig config = config("module nosuch\nmodule echo\nmodule echo\n");
    Game game = game(config, dir);
    assertEquals(1, game.modules().installed().size());
    assertEquals(List.of(Kind.MODULE_PROBLEM, Kind.MODULE_PROBLEM), kinds(config, "module"));
  }

  @Test
  void eachGameGetsItsOwnModuleInstanceAndState() throws IOException {
    Game one = game(config("module echo\necho_greeting one\n"), dir);
    Game two = game(config("module echo\necho_greeting two\n"), dir);
    assertNotSame(one.modules().installed().get(0), two.modules().installed().get(0));
    assertEquals(List.of("one"), type(one, "think echofn()"));
    assertEquals(List.of("two"), type(two, "think echofn()"));
  }

  private static final String JAR_MODULE =
      """
      package jartest;

      import com.github.unchuckable.jmush.module.ModuleContext;
      import com.github.unchuckable.jmush.module.MushModule;

      public class JarModule implements MushModule {
        public String name() {
          return "jartest";
        }

        public void install(ModuleContext context) {
          context.functions(JarFunctions.class);
          context.commands(JarCommands.class);
        }
      }
      """;

  private static final String JAR_FUNCTIONS =
      """
      package jartest;

      import com.github.unchuckable.jmush.mushcode.ExecutionContext;
      import com.github.unchuckable.jmush.mushcode.Value;
      import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

      public final class JarFunctions {
        private JarFunctions() {}

        @MushFunction(name = "jarloader")
        public static Value jarloader(ExecutionContext ctx) {
          return Value.of(JarFunctions.class.getClassLoader().getName());
        }
      }
      """;

  private static final String JAR_COMMANDS =
      """
      package jartest;

      import com.github.unchuckable.jmush.command.CallSequence;
      import com.github.unchuckable.jmush.command.CommandCall;
      import com.github.unchuckable.jmush.command.MushCommand;
      import com.github.unchuckable.jmush.model.MushObject;
      import com.github.unchuckable.jmush.mushcode.ExecutionContext;
      import com.github.unchuckable.jmush.mushcode.Notify;

      public final class JarCommands {
        private JarCommands() {}

        @MushCommand(name = "jarsay", callSequence = CallSequence.ONE_ARG)
        static void jarsay(ExecutionContext ctx, MushObject player, String text) {
          Notify.notify(ctx, player, "jar says " + text);
        }

        @MushCommand(name = "jarcall", callSequence = CallSequence.ONE_ARG)
        static void jarcall(CommandCall call) {
          Notify.notify(call.ctx(), call.player(), "jar called with " + call.arg1());
        }
      }
      """;

  @Test
  void aJarInTheModuleDirectoryLoadsInItsOwnClassLoader() throws IOException {
    Path modules = Files.createDirectories(dir.resolve("modules"));
    buildJar(modules.resolve("jartest-1.0.jar"));
    Game game = game(config("module jartest\n"), dir);
    assertEquals(
        List.of("jartest"), game.modules().installed().stream().map(MushModule::name).toList());
    // the function's class (and its LambdaMetafactory adapter) live in the jar's own loader
    assertEquals(List.of("jartest-1.0.jar"), type(game, "think jarloader()"));
    // its commands: bound parameters, and a plain CommandCall handler (a proxy from that loader)
    assertEquals(List.of("jar says hi"), type(game, "jarsay hi"));
    assertEquals(List.of("jar called with ho"), type(game, "jarcall ho"));
  }

  @Test
  void theModuleDirectoryIsConfigurable() throws IOException {
    Path plugins = Files.createDirectories(dir.resolve("plugins"));
    buildJar(plugins.resolve("jartest.jar"));
    Game game = game(config("module_directory plugins\nmodule jartest\n"), dir);
    assertEquals(List.of("jartest.jar"), type(game, "think jarloader()"));
  }

  /** Compiles the jartest module against jmush's classes into a jar with its service file. */
  private void buildJar(Path jar) throws IOException {
    Path src = Files.createDirectories(dir.resolve("src/jartest"));
    Files.writeString(src.resolve("JarModule.java"), JAR_MODULE);
    Files.writeString(src.resolve("JarFunctions.java"), JAR_FUNCTIONS);
    Files.writeString(src.resolve("JarCommands.java"), JAR_COMMANDS);
    Path classes = Files.createDirectories(dir.resolve("classes"));
    String jmush =
        Path.of(MushModule.class.getProtectionDomain().getCodeSource().getLocation().getPath())
            .toString();
    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
    int status =
        javac.run(
            null,
            null,
            null,
            "-classpath",
            jmush,
            "-d",
            classes.toString(),
            src.resolve("JarModule.java").toString(),
            src.resolve("JarFunctions.java").toString(),
            src.resolve("JarCommands.java").toString());
    assertEquals(0, status, "compiling the test module");
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
        Stream<Path> files = Files.walk(classes)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
        Files.copy(file, out);
        out.closeEntry();
      }
      out.putNextEntry(
          new JarEntry("META-INF/services/com.github.unchuckable.jmush.module.MushModule"));
      OutputStream raw = out;
      raw.write("jartest.JarModule\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
      out.closeEntry();
    }
  }
}
