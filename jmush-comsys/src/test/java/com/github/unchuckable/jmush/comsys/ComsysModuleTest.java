package com.github.unchuckable.jmush.comsys;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the oracle corpus can't show: the connection and player-creation hooks, {@code have_comsys
 * 0}, listings that would include the oracle's long-lived Public channel, and the alphabetical
 * channel order.
 */
class ComsysModuleTest {

  @TempDir Path dir;

  private static Game game(MushConfig config) {
    Database db = new Database(config);
    Players.makeMinimal(db);
    return Game.assemble(db, List.of(new ComsysModule()));
  }

  private static Game game() {
    return game(MushConfig.defaults());
  }

  /** A connected player in Limbo. */
  private static MushObject player(Game game, String name) {
    Database db = game.database();
    MushObject p = Players.create(db, name, "secret", false, m -> {});
    Locations.move(db, p, Players.startRoom(db));
    p.addFlag(Flag.CONNECTED);
    return p;
  }

  private static ExecutionContext type(Game game, MushObject who, String line) {
    return game.processor().typed(who, line);
  }

  /** What {@code to} was told during {@code ctx}'s command. */
  private static List<String> told(ExecutionContext ctx, MushObject to) {
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(to.getDbRef())) {
        lines.add(n.message());
      }
    }
    return lines;
  }

  private static MushObject god(Game game) {
    return game.database().get(Database.GOD);
  }

  @Test
  void newPlayersJoinThePublicChannelAndGuestsTheGuestsChannel() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject guest = player(game, "Guest1");
    ExecutionContext ctx = game.processor().context(alice);
    game.modules().playerCreated(ctx, alice, false);
    game.modules().playerCreated(ctx, guest, true);
    // God is never joined (C: "avoid problems with minimal db")
    game.modules().playerCreated(ctx, god(game), false);
    assertEquals(
        List.of(
            "Alias      Channel              Title",
            "pub        Public                                                         [on]",
            "You have 1 channel alias."),
        told(type(game, alice, "comlist"), alice));
    assertEquals(
        "g          Guests                                                         [on]",
        told(type(game, guest, "comlist"), guest).get(1));
    assertEquals(
        List.of("You are not on any channels."), told(type(game, god(game), "comlist"), god(game)));
  }

  @Test
  void newbieChannelIsJoinedBesidesThePublicOne() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "newbie_channel Newbie\nnewbie_calias new\n");
    MushConfig config = ConfigLoader.load(conf);
    assertEquals(List.of(), config.diagnostics());
    Game game = game(config);
    MushObject god = god(game);
    assertEquals(
        List.of("Newbie / new"),
        told(type(game, god, "think config(newbie_channel) / [config(newbie_calias)]"), god));
    MushObject alice = player(game, "Alice");
    MushObject guest = player(game, "Guest1");
    ExecutionContext ctx = game.processor().context(alice);
    game.modules().playerCreated(ctx, alice, false);
    game.modules().playerCreated(ctx, guest, true);
    // as production's comlist shows it for a new player
    assertEquals(
        List.of(
            "Alias      Channel              Title",
            "new        Newbie                                                         [on]",
            "pub        Public                                                         [on]",
            "You have 2 channel aliases."),
        told(type(game, alice, "comlist"), alice));
    assertEquals("You have 1 channel alias.", told(type(game, guest, "comlist"), guest).get(2));
  }

  @Test
  void playersMadeByCommandJoinToo() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "newbie_channel Newbie\n");
    Game game = game(ConfigLoader.load(conf));
    MushObject god = god(game);
    god.setPennies(100000);
    type(game, god, "@pcreate Carol=secret");
    type(game, god, "@robot Robby=secret");
    assertEquals(List.of("Newbie", "Public"), channelsOf(game, "Carol"));
    // C joins a robot to the public channel like any player
    assertEquals(List.of("Public"), channelsOf(game, "Robby"));
  }

  private static List<String> channelsOf(Game game, String player) {
    Database db = game.database();
    return Comsys.of(db).aliasList(db.playerByName(player).getDbRef()).stream()
        .map(alias -> alias.channel.name)
        .toList();
  }

  @Test
  void loudChannelsAnnounceConnectsInAlphabeticalOrder() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject bob = player(game, "Bob");
    MushObject god = god(game);
    for (String name : List.of("Zed", "alpha")) {
      type(game, god, "@ccreate " + name);
      type(game, god, "@channel " + name + "=loud");
      type(game, alice, "addcom " + name.toLowerCase() + "=" + name);
      type(game, bob, "addcom " + name.toLowerCase() + "=" + name);
    }
    ExecutionContext ctx = game.processor().context(bob);
    game.modules().connected(ctx, bob);
    assertEquals(
        List.of("[alpha] Bob has connected.", "[Zed] Bob has connected."), told(ctx, alice));

    // disconnecting: told first, then off the hearing list
    bob.removeFlag(Flag.CONNECTED);
    ctx = game.processor().context(bob);
    game.modules().disconnected(ctx, bob);
    assertEquals(
        List.of("[alpha] Bob has disconnected.", "[Zed] Bob has disconnected."), told(ctx, alice));
    ExecutionContext said = type(game, alice, "zed hi");
    assertEquals(List.of("[Zed] Alice says, \"hi\""), told(said, alice));
    assertEquals(List.of(), told(said, bob));
  }

  @Test
  void hiddenPlayersAndQuietChannelsAnnounceNothing() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject bob = player(game, "Bob");
    MushObject god = god(game);
    type(game, god, "@ccreate Loud");
    type(game, god, "@channel Loud=loud");
    type(game, god, "@ccreate Calm");
    for (MushObject p : List.of(alice, bob)) {
      type(game, p, "addcom l=Loud");
      type(game, p, "addcom c=Calm");
    }
    bob.addFlag(Flag.DARK);
    ExecutionContext ctx = game.processor().context(bob);
    game.modules().connected(ctx, bob);
    assertEquals(List.of(), told(ctx, alice));
    bob.removeFlag(Flag.DARK);
    type(game, bob, "l off");
    ctx = game.processor().context(bob);
    game.modules().connected(ctx, bob);
    assertEquals(List.of(), told(ctx, alice));
  }

  @Test
  void channelsAreListedAlphabetically() {
    Game game = game();
    MushObject god = god(game);
    for (String name : List.of("gamma", "Beta", "alpha")) {
      type(game, god, "@ccreate " + name);
    }
    List<String> names =
        told(type(game, god, "@clist"), god).stream()
            .skip(1)
            .map(line -> line.split(" ")[0])
            .toList();
    assertEquals(List.of("alpha", "Beta", "gamma", "Guests", "Public", "There"), names);
  }

  @Test
  void fullListing() {
    Game game = game();
    MushObject god = god(game);
    MushObject alice = player(game, "Alice");
    type(game, god, "@ccreate Chat");
    type(game, god, "@channel Chat=loud");
    type(game, god, "@channel/charge Chat=3");
    type(game, god, "@channel/lock/transmit Chat=me");
    type(game, alice, "addcom c=Chat");
    alice.setPennies(10);
    type(game, alice, "c hello");
    List<String> lines = told(type(game, god, "@clist/full"), god);
    assertEquals(
        "Channel              Flags     Locks  Charge  Balance  Users  Messages  Owner",
        lines.get(0));
    assertEquals(
        "Chat                 -LJXRjxr  -X-         3        3      1         2  #1", lines.get(1));
    assertEquals("There are 3 channels.", lines.get(lines.size() - 1));
    assertEquals(List.of("#" + alice.getDbRef().number()), cwho(game, god, "Chat"));
  }

  private static List<String> cwho(Game game, MushObject who, String channel) {
    return told(type(game, who, "think cwho(" + channel + ")"), who);
  }

  @Test
  void theLastMemberLeavesSilently() {
    // C frees the list without rebuilding connect_who (which then points at freed memory)
    Game game = game();
    MushObject god = god(game);
    MushObject alice = player(game, "Alice");
    type(game, god, "@ccreate Chat");
    type(game, alice, "addcom c=Chat");
    assertEquals(List.of("You leave channel Chat."), told(type(game, alice, "delcom c"), alice));
    assertEquals(List.of(), cwho(game, god, "Chat"));
    assertEquals(List.of(), told(type(game, god, "@cemit Chat=anyone?"), alice));
  }

  @Test
  void withHaveComsysOffNothingWorks() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "have_comsys 0\n");
    Game game = game(ConfigLoader.load(conf));
    MushObject god = god(game);
    assertEquals(List.of("Comsys disabled."), told(type(game, god, "addcom pub=Public"), god));
    assertEquals(List.of("Comsys disabled."), told(type(game, god, "@ccreate X"), god));
    assertEquals(List.of("#-1 NO PERMISSION TO USE"), cwho(game, god, "Public"));
    // still listed, as C's @clist doesn't check
    assertEquals("There are 2 channels.", told(type(game, god, "@clist"), god).get(3));
    // and new players aren't joined
    MushObject alice = player(game, "Alice");
    game.modules().playerCreated(game.processor().context(alice), alice, false);
    assertEquals(List.of("Comsys disabled."), told(type(game, alice, "comlist"), alice));
  }

  @Test
  void slavesDontUseAliases() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    type(game, alice, "addcom pub=Public");
    alice.addFlag(Flag.SLAVE);
    assertEquals(
        List.of("Huh?  (Type \"help\" for help.)"), told(type(game, alice, "pub hi"), alice));
  }

  @Test
  void theModuleClaimsItsDirectives() {
    Game game = game();
    for (String directive :
        List.of(
            "have_comsys", "public_channel", "guests_channel", "public_calias", "guests_calias")) {
      assertEquals(
          List.of(),
          game.config().diagnostics().stream()
              .filter(d -> d.directive().equals(directive))
              .toList(),
          directive);
    }
    assertEquals(DbRef.of(1), Comsys.of(game.database()).channel("Public").owner);
  }

  @Test
  void destroyingAPlayerClearsItsMembershipsAndHandsItsChannelsToTheDestroyer() {
    Game game = game();
    Database db = game.database();
    MushObject alice = player(game, "Alice");
    MushObject bob = player(game, "Bob");
    ExecutionContext ctx = game.processor().context(alice);
    game.modules().playerCreated(ctx, alice, false);
    game.modules().playerCreated(ctx, bob, false);
    Comsys comsys = Comsys.of(db);
    Channel pub = comsys.channel("Public");
    pub.owner = alice.getDbRef();
    assertEquals(2, pub.who.size());
    type(game, god(game), "@destroy/override *Alice");
    type(game, god(game), "@dbck");
    assertEquals(god(game).getDbRef(), pub.owner);
    assertEquals(List.of(bob.getDbRef()), pub.who.stream().map(m -> m.player).toList());
    assertEquals(List.of(), comsys.aliasList(alice.getDbRef()));
    assertEquals(null, comsys.alias(alice.getDbRef(), "pub"));
  }

  @Test
  void channelsAliasesAndLocksSurviveADumpAndALoad() throws IOException {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject god = god(game);
    type(game, god, "@ccreate Chat");
    type(game, god, "@channel Chat=loud");
    type(game, god, "@clock/join Chat=" + alice.getDbRef());
    type(game, god, "@cdesc Chat=Just chatting.");
    type(game, alice, "addcom ch=Chat");
    type(game, alice, "comtitle ch=The Great");
    type(game, alice, "addcom pub=Public");
    type(game, alice, "comtitle pub=");
    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(game.database(), store);
    game.modules().sections().forEach(persistence::attach);
    assertEquals(true, persistence.dump());

    Database db = new Database(MushConfig.defaults());
    Persistence loaded = new Persistence(db, store);
    assertEquals(true, loaded.load());
    Game again = Game.assemble(db, List.of(new ComsysModule()));
    again.modules().sections().forEach(loaded::attach);
    MushObject god2 = db.get(Database.GOD);
    // the saved state reads back the same
    assertEquals(new ComsysSection().save(game.database()), new ComsysSection().save(db));
    assertEquals(
        told(type(game, god, "@clist/full"), god), told(type(again, god2, "@clist/full"), god2));
    // nobody is connected after a load; Alice logs in again
    MushObject alice2 = db.get(alice.getDbRef());
    alice2.addFlag(Flag.CONNECTED);
    again.modules().connected(again.processor().context(alice2), alice2);
    assertEquals(
        told(type(game, alice, "comlist"), alice), told(type(again, alice2, "comlist"), alice2));
  }

  @Test
  void comsysBugHearsEveryChannelLine() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "comsys_bug 3\n");
    Game game = game(ConfigLoader.load(conf));
    MushObject alice = player(game, "Alice");
    MushObject god = god(game);
    type(game, god, "@create Monitor");
    MushObject monitor = game.database().get(DbRef.of(3));
    assertEquals("Monitor", monitor.getName());
    type(game, god, "@comsyshook Monitor=[set(me,SEEN:%0/%1/[name(%#)])]");
    type(game, alice, "addcom pub=Public");
    type(game, alice, "pub hello");
    assertEquals(
        "Public/[Public] Alice says, \"hello\"/Alice",
        monitor.getAttribute(game.database().attributes().lookup("SEEN")).text());
    // without comsys_bug, nothing (and COMSYSHOOK is an ordinary attribute name)
    game = game();
    alice = player(game, "Alice");
    type(game, god(game), "@create Monitor");
    assertEquals(
        List.of("Huh?  (Type \"help\" for help.)"),
        told(type(game, god(game), "@comsyshook Monitor=x"), god(game)));
  }
}
