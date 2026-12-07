package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Help files: the index C's {@code mkindx}/{@code helpindex_read} build (what the oracle corpus,
 * {@code commands-help.json}, can't vary: the file), evaluated help files and the config lines.
 */
class HelpCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushConfig config;
  private MushObject player;
  private CommandProcessor processor;

  private void start(String conf, String help) throws IOException {
    Files.createDirectories(dir.resolve("text"));
    Files.writeString(dir.resolve("text/help.txt"), help);
    Files.writeString(dir.resolve("text/plus.txt"), "& plus\nYou are %n, [add(1,2)] add(1,2)  x\n");
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    config = ConfigLoader.load(file);
    db = new Database(config);
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    MushObject god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .addFlag(Flag.CONNECTED);
    for (MushObject x : List.of(room, god, player)) {
      db.add(x);
    }
    for (MushObject x : List.of(god, player)) {
      Locations.move(db, x, room.getDbRef());
    }
    HelpFiles.load(config, dir).attach(db);
    processor =
        new CommandProcessor(
            CommandTable.of(BuiltinCommands.all(), config), TestParsers.PARSER, db);
  }

  private List<String> type(String line) {
    ExecutionContext ctx = processor.typed(player, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(player.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  @Test
  void earlierTopicsOwnSharedPrefixes() {
    HelpFile file = HelpFile.of("& help\nintro\n& abcd\nfirst\n& ab\nsecond\n& abc\nthird\n");
    assertEquals(List.of("first"), file.lines(file.position("ab")));
    assertEquals(List.of("first"), file.lines(file.position("abc")));
    // "ab" and "abc" were taken as prefixes of "abcd", so they're never listed
    assertEquals(List.of("abcd"), file.matching("ab*"));
    assertEquals(-1, file.position("abcde"));
  }

  @Test
  void topicNamesAreSqueezedCutAndLowercased() {
    HelpFile file =
        HelpFile.of("&\t  Two  Words\none\n& page \ntwo\n& " + "x".repeat(40) + "\nthree\n");
    assertEquals(List.of("one"), file.lines(file.position("two words")));
    // a trailing space keeps the full name out, but its prefixes in
    assertEquals(List.of("two"), file.lines(file.position("page")));
    assertEquals(-1, file.position("page "));
    assertEquals(List.of("two words", "x".repeat(30)), file.matching("*"));
  }

  @Test
  void longLinesAreReadInFgetsChunks() {
    // mkindx reads 89 characters at a time: a chunk starting with & starts a topic
    String longLine = "y".repeat(89) + "& hidden\n";
    HelpFile file = HelpFile.of("& top\n" + longLine + "& next\nz\n");
    assertEquals(List.of(longLine.substring(0, 97)), file.lines(file.position("top")));
    assertEquals(List.of(), file.lines(file.position("hidden")));
    // help_write reads 7998 at a time: each chunk is its own line
    String huge = "w".repeat(9000);
    HelpFile big = HelpFile.of("& big\n" + huge + "\n");
    assertEquals(List.of("w".repeat(7998), "w".repeat(1002)), big.lines(big.position("big")));
  }

  @Test
  void helpShowsTopicsListsMatchesAndSkipsEmptyLines() throws IOException {
    start("", "& help\nWelcome.\n\n \n& beta\nB\n& alpha\nA\n& alphabet\nAB\n");
    assertEquals(List.of("Welcome.", " "), type("help"));
    assertEquals(List.of("A"), type("help ALPH"));
    assertEquals(
        List.of("Here are the entries which match '*a*':", "alpha  alphabet  beta  "),
        type("help *a*"));
    assertEquals(List.of("No entry for 'gamma'."), type("help gamma"));
    assertEquals(List.of("Permission denied."), type("wizhelp"));
    // no wizhelp.txt: no topics
    player.addFlag(Flag.WIZARD);
    assertEquals(List.of("No entry for 'help'."), type("wizhelp"));
  }

  @Test
  void anEvaluatedHelpFileRunsItsLinesForThePlayer() throws IOException {
    start("helpfile +help text/plus\n", "& help\nx\n");
    assertEquals(List.of("You are Player, 3 add(1,2)  x"), type("+help plus"));
  }

  @Test
  void problemLinesAreReported() throws IOException {
    start(
        "raw_helpfile news\nhelpfile help text/other\nhelpfile think text/plus\n"
            + "helpfile x "
            + "p".repeat(65)
            + "\n",
        "& help\nx\n");
    List<String> details = new ArrayList<>();
    for (MushConfig.Diagnostic d : config.diagnostics()) {
      if (d.kind() == MushConfig.Diagnostic.Kind.INVALID_VALUE) {
        details.add(d.detail());
      }
    }
    assertTrue(details.contains("needs a command and a path: news"), details::toString);
    assertTrue(
        details.contains("help already shows text/help (C keeps the first file)"),
        details::toString);
    assertTrue(details.contains("think is a built-in command (the built-in stays)"));
    assertTrue(details.stream().anyMatch(d -> d.startsWith("path longer than 64")));
    // think stays think
    assertEquals(List.of(), type("think"));
    assertEquals(List.of("x"), type("help"));
  }
}
