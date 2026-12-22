package com.github.unchuckable.jmush.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the oracle corpus can't show: the login, disconnection, destruction and dump hooks, saving,
 * {@code have_mailer 0}, and {@code @malias/status}'s slot count.
 */
class MailModuleTest {

  @TempDir Path dir;

  private static final Instant START = Instant.parse("2026-12-06T12:00:00Z");

  private static Game game(MushConfig config) {
    Database db = new Database(config);
    db.setClock(Clock.fixed(START, ZoneId.of("Europe/Berlin")));
    Players.makeMinimal(db);
    return Game.assemble(db, List.of(new MailModule()));
  }

  private static Game game() {
    return game(MushConfig.defaults());
  }

  /** A connected player in Limbo. */
  private static MushObject player(Game game, String name) {
    Database db = game.database();
    MushObject p = TestGames.player(db, name);
    Locations.move(db, p, Players.startRoom(db));
    p.addFlag(Flag.CONNECTED);
    return p;
  }

  private static ExecutionContext type(Game game, MushObject who, String line) {
    return game.processor().typed(who, line);
  }

  /** What {@code to} was told during {@code ctx}'s command. */
  private static List<String> told(ExecutionContext ctx, MushObject to) {
    return TestGames.told(ctx, to);
  }

  private static MushObject god(Game game) {
    return game.database().get(Database.GOD);
  }

  private static List<String> listing(Game game, MushObject who) {
    List<String> lines = told(type(game, who, "@mail"), who);
    return lines.subList(1, lines.size() - 1);
  }

  @Test
  void loginTellsWhatTheMailboxHolds() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    ExecutionContext ctx = game.processor().context(alice);
    game.modules().loggedIn(ctx, alice);
    assertEquals(List.of("MAIL: You have no mail."), told(ctx, alice));

    type(game, alice, "@mail/quick me/One=1");
    type(game, alice, "@mail me=Two");
    type(game, alice, "-2");
    type(game, alice, "@mail/urgent");
    type(game, alice, "@mail 1");
    ctx = game.processor().context(alice);
    game.modules().loggedIn(ctx, alice);
    assertEquals(
        List.of(
            "MAIL: 2 messages in folder 0 [unnamed] (1 unread, 0 cleared).",
            "URGENT MAIL: You have 1 urgent messages in folder 0 [unnamed]."),
        told(ctx, alice));
  }

  @Test
  void statisticsTellReadUnreadAndClearedApart() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject bob = player(game, "Bob");
    type(game, alice, "@mail/quick Bob/A=1");
    type(game, alice, "@mail/quick Bob/B=22");
    type(game, alice, "@mail/quick Bob/C=333");
    type(game, bob, "@mail/quick Bob/D=4444");
    type(game, bob, "@mail 1");
    type(game, bob, "@mail/clear 2");
    MushObject god = god(game);
    assertEquals(
        List.of("There are 4 messages in the mail spool."),
        told(type(game, god, "@mail/stats"), god));
    assertEquals(
        List.of("MAIL: There are 4 msgs in the mail spool, 2 unread, 1 cleared."),
        told(type(game, god, "@mail/dstats"), god));
    // each text ends with a space, which counts
    assertEquals(
        List.of(
            "MAIL: There are 1 old msgs in the mail spool, totalling 2 characters.",
            "MAIL: There are 2 new msgs in the mail spool, totalling 9 characters.",
            "MAIL: There are 1 cleared msgs in the mail spool, totalling 3 characters."),
        told(type(game, god, "@mail/fstats"), god));
    String date = "Last is dated Sun Dec 6 13:00:00 2026";
    assertEquals(
        List.of(
            "Mail statistics for Bob:",
            "1 messages sent, 1 unread, 0 cleared.",
            "4 messages received, 2 unread, 1 cleared.",
            date),
        told(type(game, god, "@mail/dstats Bob"), god).stream()
            .map(line -> line.replace("  ", " "))
            .toList());
    assertEquals(
        List.of(
            "Mail statistics for Alice:",
            "3 messages sent, 1 unread, 1 cleared, totalling 9 characters.",
            "0 messages received, 0 unread, 0 cleared, totalling 0 characters."),
        told(type(game, god, "@mail/fstats Alice"), god));
  }

  @Test
  void disconnectingPurgesClearedMail() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    type(game, alice, "@mail/quick me/One=1");
    type(game, alice, "@mail/quick me/Two=2");
    type(game, alice, "@mail/clear 1");
    ExecutionContext ctx = game.processor().context(alice);
    game.modules().disconnecting(ctx, alice);
    assertEquals(List.of("MAIL: Mailbox purged."), told(ctx, alice));
    List<String> left = listing(game, alice);
    assertEquals(1, left.size());
    assertTrue(left.get(0).endsWith("Sub: Two"), left.get(0));
  }

  @Test
  void aDestroyedPlayersCurrentFolderGoes() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject bob = player(game, "Bob");
    type(game, alice, "@mail/quick Bob/One=1");
    type(game, alice, "@mail/quick Bob/Two=2");
    type(game, bob, "@mail/file 2=3");
    ExecutionContext ctx = game.processor().context(god(game));
    game.modules().playerDestroyed(ctx, bob, god(game));
    Mail mail = Mail.of(game.database());
    // do_mail_clear only clears the current folder, so folder 3's message stays
    assertEquals(1, mail.box(bob.getDbRef().number()).size());
    assertEquals(3, mail.box(bob.getDbRef().number()).get(0).folder());
  }

  @Test
  void dumpsExpireOldUnsafeMail() {
    Game game = game();
    MushObject alice = player(game, "Alice");
    type(game, alice, "@mail/quick me/Old=1");
    type(game, alice, "@mail/quick me/Kept=2");
    type(game, alice, "@mail/safe 2");
    Database db = game.database();
    db.setClock(Clock.fixed(START.plus(Duration.ofDays(14)), db.clock().getZone()));
    game.modules().beforeDump(game.processor().context(god(game)));
    assertEquals(2, listing(game, alice).size(), "14 days is not more than mail_expiration");
    db.setClock(Clock.fixed(START.plus(Duration.ofDays(15)), db.clock().getZone()));
    game.modules().beforeDump(game.processor().context(god(game)));
    List<String> left = listing(game, alice);
    assertEquals(1, left.size());
    assertTrue(left.get(0).endsWith("Sub: Kept"), left.get(0));
  }

  @Test
  void aNegativeExpirationKeepsEverything() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "mail_expiration -1\n");
    Game game = game(ConfigLoader.load(conf));
    MushObject alice = player(game, "Alice");
    type(game, alice, "@mail/quick me/Old=1");
    Database db = game.database();
    db.setClock(Clock.fixed(START.plus(Duration.ofDays(400)), db.clock().getZone()));
    game.modules().beforeDump(game.processor().context(god(game)));
    assertEquals(1, listing(game, alice).size());
  }

  @Test
  void aRecipientThatIsntAPlayerLosesTheTextForEveryone() {
    Game game = game();
    MushObject god = god(game);
    // God may name any object: Limbo comes after God, and its delete_mail_message frees the text
    assertEquals(
        List.of(
            "MAIL: You sent your message to Wizard.",
            "MAIL: You have a new message from Wizard.",
            "MAIL: You cannot send mail to non-existent people."),
        told(type(game, god, "@mail/quick me #0/Lost=gone"), god));
    List<String> read = told(type(game, god, "@mail 1"), god);
    assertEquals(Mail.MISSING_MESSAGE, read.get(3));
  }

  @Test
  void aliasSlotsGrowByTwoAndNeverShrink() {
    Game game = game();
    MushObject god = god(game);
    type(game, god, "@malias *a=me");
    assertEquals(
        List.of("MAIL: Number of mail aliases defined: 1", "MAIL: Allocated slots 2"),
        told(type(game, god, "@malias/status"), god));
    type(game, god, "@malias *b=me");
    type(game, god, "@malias *c=me");
    type(game, god, "@malias/delete *a");
    assertEquals(
        List.of("MAIL: Number of mail aliases defined: 2", "MAIL: Allocated slots 4"),
        told(type(game, god, "@malias/status"), god));
  }

  @Test
  void aDisabledMailerRefusesAndHasNoLeadIns() throws IOException {
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "have_mailer 0\n");
    Game game = game(ConfigLoader.load(conf));
    MushObject god = god(game);
    assertEquals(List.of("Mailer is disabled."), told(type(game, god, "@mail"), god));
    assertEquals(List.of("Mailer is disabled."), told(type(game, god, "@malias"), god));
    assertEquals(List.of("Huh?  (Type \"help\" for help.)"), told(type(game, god, "-text"), god));
    // the hooks stay quiet too
    ExecutionContext ctx = game.processor().context(god);
    game.modules().loggedIn(ctx, god);
    game.modules().disconnecting(ctx, god);
    assertEquals(List.of(), told(ctx, god));
  }

  @Test
  void theModuleClaimsItsDirectives() {
    Game game = game();
    for (String directive : List.of("have_mailer", "mail_expiration")) {
      assertTrue(
          game.database().config().diagnostics().stream()
              .noneMatch(d -> d.directive().equals(directive)),
          directive);
    }
  }

  @Test
  void theMailSurvivesADump() throws IOException {
    Game game = game();
    MushObject alice = player(game, "Alice");
    MushObject god = god(game);
    type(game, alice, "@mail/quick me Wizard/Shared=Same text");
    type(game, alice, "@mail/quick me/Second=Other");
    type(game, alice, "@mail/tag 2");
    type(game, alice, "@malias *pals=me Wizard");
    type(game, god, "@malias *staff=me");
    type(game, god, "@malias/desc *staff=The staff");

    SqliteStore store = new SqliteStore(dir.resolve("jmush.db"));
    Persistence persistence = new Persistence(game.database(), store);
    game.modules().sections().forEach(persistence::attach);
    assertEquals(true, persistence.dump());

    Database db = new Database(MushConfig.defaults());
    db.setClock(game.database().clock());
    Persistence loaded = new Persistence(db, store);
    assertEquals(true, loaded.load());
    Game again = Game.assemble(db, List.of(new MailModule()));
    again.modules().sections().forEach(loaded::attach);
    assertEquals(new MailSection().save(game.database()), new MailSection().save(db));
    MushObject alice2 = db.get(alice.getDbRef());
    alice2.addFlag(Flag.CONNECTED);
    MushObject god2 = db.get(Database.GOD);
    for (String command : List.of("@mail", "@mail 1", "@mail/list", "@malias")) {
      assertEquals(
          told(type(game, alice, command), alice), told(type(again, alice2, command), alice2));
    }
    assertEquals(
        told(type(game, god, "@malias/list"), god), told(type(again, god2, "@malias/list"), god2));
    // the shared text is counted once per copy: Wizard's copy outlives Alice's
    type(again, alice2, "@mail/clear 1");
    type(again, alice2, "@mail/purge");
    assertEquals("Same text ", told(type(again, god2, "@mail 1"), god2).get(3));
    // slots are as many as the loaded aliases, as malias_read sets them
    assertEquals("MAIL: Allocated slots 2", told(type(again, god2, "@malias/status"), god2).get(1));
  }

  @Test
  void mailSeparatorEndsForwardedText() throws IOException {
    // vanilla without the switch: the forwarded text as it was stored
    Game game = game();
    MushObject alice = player(game, "Alice");
    type(game, alice, "@mail/quick me/One=first");
    type(game, alice, "@mail/fwd 1=me");
    String vanilla = alice.getAttribute(BuiltinAttributes.MAILMSG).text();
    assertTrue(vanilla.startsWith("first"), vanilla);
    Path conf = dir.resolve("netmush.conf");
    Files.writeString(conf, "mail_separator yes\n");
    game = game(ConfigLoader.load(conf));
    alice = player(game, "Alice");
    type(game, alice, "@mail/quick me/One=first");
    type(game, alice, "@mail/fwd 1=me");
    assertEquals(
        vanilla + "%r" + MailSupport.DASH_LINE + "%r",
        alice.getAttribute(BuiltinAttributes.MAILMSG).text());
  }
}
