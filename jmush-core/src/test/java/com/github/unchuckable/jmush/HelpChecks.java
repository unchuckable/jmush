package com.github.unchuckable.jmush;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.command.HelpFile;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Checks of the help texts the core and the modules add to the game's help files. */
public final class HelpChecks {

  private static final List<String> COMMANDS = List.of("help", "wizhelp");

  private HelpChecks() {}

  /** The development game's {@code text/<command>.txt}: TinyMUSH's (tests run in a module). */
  public static HelpFile gameHelp(String command) throws IOException {
    return HelpFile.of(Files.readAllBytes(Path.of("../game/text", command + ".txt")));
  }

  /**
   * {@code module}'s help is well-formed and has every command and function of {@code providers}.
   */
  public static void assertDocumented(MushModule module, Class<?>... providers) throws IOException {
    Set<String> topics = new HashSet<>();
    for (String command : COMMANDS) {
      topics.addAll(gameHelp(command).topics());
      String text = module.help(command);
      if (text != null) {
        assertWellFormed(command, text);
        topics.addAll(HelpFile.of(text).topics());
      }
    }
    for (Class<?> provider : providers) {
      for (Method method : provider.getDeclaredMethods()) {
        MushCommand command = method.getAnnotation(MushCommand.class);
        if (command != null) {
          assertTrue(topics.contains(command.name()), "no help for " + command.name());
        }
        MushFunction function = method.getAnnotation(MushFunction.class);
        if (function != null) {
          String topic = CLocale.toLower(function.name()) + "()";
          assertTrue(topics.contains(topic), "no help for " + topic);
        }
      }
    }
  }

  /** {@code text} fits a terminal, has no lines players wouldn't see, and hides no game topic. */
  public static void assertWellFormed(String command, String text) throws IOException {
    assertNotNull(text);
    assertTrue(text.startsWith("& ") && text.endsWith("\n"), text);
    int topics = 0;
    for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
      assertTrue(line.length() < 80, () -> "too long: " + line);
      assertTrue(line.chars().allMatch(c -> c >= ' ' && c < 127), () -> "not ASCII: " + line);
      assertTrue(!line.isEmpty(), "help leaves out empty lines: use one with a space");
      if (line.startsWith("&")) {
        topics++;
        assertTrue(line.length() <= 32, () -> "topic cut at 30 characters: " + line);
      }
    }
    HelpFile own = HelpFile.of("").with(List.of(text));
    assertEquals(topics, own.topics().size(), "a topic twice");
    for (String topic : own.topics()) {
      assertTrue(!gameHelp(command).topics().contains(topic), "the game's topic wins: " + topic);
    }
  }
}
