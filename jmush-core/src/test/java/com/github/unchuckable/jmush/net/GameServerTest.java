package com.github.unchuckable.jmush.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Connections.TextFile;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.persist.MemoryStore;
import com.github.unchuckable.jmush.persist.Persistence;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link GameServer} over real sockets: logging in, talking, WHO, QUIT/LOGOUT, quotas. */
class GameServerTest {

  @TempDir Path dir;

  /** {@code record_login}'s report of the previous login, as a regular expression. */
  private static final String LAST_CONNECT =
      "Last connect was from 127\\.0\\.0\\.1 on [^\\r]+\\.\\r\\n";

  /** The look at Limbo that ends a login: the Wizard's and a mortal's, alone or with Wizard. */
  private static final String WIZARD_LOOK = "Limbo\\(#0\\w*\\)\\r\\n";

  private static final String MORTAL_LOOK = "Limbo\r\nContents:\r\nWizard\r\n";

  private GameServer server;
  private Thread thread;
  private Database db;
  private int port;
  private final List<Client> clients = new ArrayList<>();

  private void start(String conf) throws IOException {
    start(conf, database -> {});
  }

  private void start(String conf, Consumer<Database> setup) throws IOException {
    MushConfig config = TestGames.config(dir, conf);
    db = new Database(config);
    Players.makeMinimal(db);
    setup.accept(db);
    CommandProcessor processor =
        new CommandProcessor(
            CommandTable.of(BuiltinCommands.all(), config),
            new MushcodeParser(TestParsers.BUILTINS.forConfig(config), config),
            db);
    TextFiles files =
        TextFiles.none()
            .with(TextFile.CONNECT, "CONNECT SCREEN\n")
            .with(TextFile.MOTD, "MOTD FILE\n")
            .with(TextFile.NEWUSER, "NEW USER\n")
            .with(TextFile.QUIT, "BYE\n")
            .with(TextFile.DOWN, "DOWN SCREEN\n")
            .with(TextFile.FULL, "FULL SCREEN\n")
            .with(TextFile.HTMLCONN, "<HTML SCREEN>\n")
            .with(TextFile.BADSITE, "BADSITE SCREEN\n")
            .with(TextFile.GUEST, "GUEST FILE\n")
            .with(TextFile.REGISTER, "REGISTER SCREEN\n")
            .with(TextFile.CREATE_REGISTER, "CREATE REGISTER\n");
    server = new GameServer(processor, files);
    port = server.bind(new InetSocketAddress("127.0.0.1", 0));
    thread =
        new Thread(
            () -> {
              try {
                server.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    thread.start();
  }

  private void start() throws IOException {
    start("");
  }

  @AfterEach
  void stop() throws Exception {
    for (Client c : clients) {
      c.socket.close();
    }
    if (server != null) {
      server.shutdown();
      thread.join(5000);
    }
  }

  private Client client() throws IOException {
    Client c = new Client(new Socket("127.0.0.1", port));
    clients.add(c);
    return c;
  }

  private static final AtomicInteger SENTINELS = new AtomicInteger();

  /** A telnet-less test connection. */
  private static final class Client {
    final Socket socket;
    final InputStream in;
    final OutputStream out;
    private final StringBuilder pending = new StringBuilder();

    Client(Socket socket) throws IOException {
      this.socket = socket;
      socket.setSoTimeout(5000);
      this.in = socket.getInputStream();
      this.out = socket.getOutputStream();
    }

    void send(String line) throws IOException {
      out.write((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
    }

    /** Everything received up to and including {@code marker}. */
    String readUntil(String marker) throws IOException {
      byte[] buf = new byte[4096];
      while (pending.indexOf(marker) < 0) {
        int n = in.read(buf);
        if (n < 0) {
          throw new IOException("closed before " + marker + "; got: " + pending);
        }
        pending.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
      }
      int end = pending.indexOf(marker) + marker.length();
      String result = pending.substring(0, end);
      pending.delete(0, end);
      return result;
    }

    /** A logged-in connection's output for {@code line}, closed off with a think sentinel. */
    String command(String line) throws IOException {
      send(line);
      return sync();
    }

    /**
     * Everything received until a think sentinel comes back, without the sentinel -- or other
     * connections' sentinels: think reaches every connection of the player.
     */
    String sync() throws IOException {
      String marker = "SYNC-" + SENTINELS.incrementAndGet() + "\r\n";
      send("think " + marker.trim());
      String got = readUntil(marker);
      return got.substring(0, got.length() - marker.length()).replaceAll("SYNC-\\d+\r\n", "");
    }

    /** Whether the server closed the connection (reading everything left first). */
    boolean closed() throws IOException {
      byte[] buf = new byte[4096];
      try {
        while (true) {
          int n = in.read(buf);
          if (n < 0) {
            return true;
          }
          pending.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
        }
      } catch (SocketTimeoutException e) {
        return false;
      }
    }

    String rest() {
      String s = pending.toString();
      pending.setLength(0);
      return s;
    }
  }

  private Client connectedAs(String name, String password) throws IOException {
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect " + name + " " + password);
    c.sync();
    return c;
  }

  @Test
  void aNewConnectionSeesPuebloGreetingAndTheConnectScreen() throws IOException {
    start();
    Client c = client();
    assertEquals(
        "This world is Pueblo 1.0 enhanced\r\n\r\nCONNECT SCREEN\r\n",
        c.readUntil("CONNECT SCREEN\r\n"));
  }

  @Test
  void wizardConnectsWithTheMinimalDatabasePassword() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect Wizard potrzebie");
    String login = c.command("think %# [loc(me)]").trim();
    assertTrue(login.matches("MOTD FILE\r\n" + WIZARD_LOOK + "#1 #0"), login);
    assertTrue(db.get(1).hasFlag(Flag.CONNECTED));
  }

  @Test
  void badPasswordsFailAndTheThirdDropsTheConnection() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    for (int i = 0; i < 3; i++) {
      c.send("connect Wizard wrong");
      c.readUntil(GameServer.CONNECT_FAIL);
    }
    assertTrue(c.closed());
  }

  @Test
  void anythingElseShowsTheConnectScreenAgainAndWhoIsCaseSensitive() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("who");
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("WHO");
    assertEquals(
        "Player Name        On For Idle  Doing\r\n0 Players logged in, 0 record, no maximum.\r\n",
        c.readUntil("maximum.\r\n"));
  }

  @Test
  void infoSummarizesTheGameBeforeAndAfterLogin() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("INFO");
    String info = c.readUntil("### End INFO\r\n");
    assertTrue(info.startsWith("### Begin INFO 1\r\nName: "), info);
    assertTrue(info.contains("\r\nConnected: 0\r\nSize: 2\r\nVersion: TinyMUSH 3.0.p4\r\n"), info);
    Client wizard = connectedAs("Wizard", "potrzebie");
    wizard.send("INFO");
    assertTrue(wizard.readUntil("### End INFO\r\n").contains("\r\nConnected: 1\r\n"));
  }

  @Test
  void createMakesAPlayerInTheStartingRoomAndOthersHearIt() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Newbie secret");
    assertEquals(
        "NEW USER\r\n" + MORTAL_LOOK + "#2 #0 #0",
        c.command("think %# [loc(me)] [home(me)]").trim());
    assertEquals("Newbie has connected.\r\n", wizard.sync());
    c.send("QUIT");
    assertTrue(c.closed());
    assertEquals("BYE\r\n", c.rest());
    assertEquals("Newbie has disconnected.\r\n", wizard.sync());
    // the password works, and the name is taken
    Client again = client();
    again.readUntil("CONNECT SCREEN\r\n");
    again.send("create newbie other");
    again.readUntil(GameServer.CREATE_FAIL);
    again.send("connect newbie secret");
    String login = again.command("think %#").trim();
    assertTrue(login.matches("MOTD FILE\r\n" + LAST_CONNECT + MORTAL_LOOK + "#2"), login);
  }

  @Test
  void speechReachesEveryConnectionOfEveryoneInTheRoom() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client second = connectedAs("Wizard", "potrzebie");
    // the reconnect is announced to the room, not to the player's own connections -- but they all
    // hear record_login's report of the previous login and the look
    String report = wizard.sync();
    assertTrue(report.matches(LAST_CONNECT + WIZARD_LOOK), report);
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Talker pw");
    c.sync();
    wizard.sync();
    second.sync();
    assertEquals("You say \"hello\"\r\n", c.command("say hello"));
    assertEquals("Talker says \"hello\"\r\n", wizard.sync());
    assertEquals("Talker says \"hello\"\r\n", second.sync());
    assertEquals("", c.command("@pemit #1=psst"));
    assertEquals("psst\r\n", wizard.sync());
    assertEquals("psst\r\n", second.sync());
  }

  @Test
  void whoListsConnectedPlayersNewestFirst() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Second pw");
    c.sync();
    String who = c.command("WHO");
    assertTrue(
        who.matches(
            "Player Name        On For Idle  Doing\r\n"
                + "Second              00:00   0s  \r\n"
                + "Wizard              00:00 +\\d+s  \r\n"
                + "2 Players logged in, 2 record, no maximum.\r\n"),
        who);
    // a wizard sees the expanded form
    assertEquals("Second has connected.\r\n", wizard.sync());
    String wizardWho = wizard.command("who");
    assertTrue(
        wizardWho.startsWith("Player Name        On For Idle   Room    Cmds   Host\r\n"),
        wizardWho);
    assertTrue(wizardWho.contains("Second              00:00   "), wizardWho);
  }

  @Test
  void logoutReturnsToTheConnectScreen() throws IOException {
    start();
    Client c = connectedAs("Wizard", "potrzebie");
    c.send("LOGOUT");
    c.readUntil("CONNECT SCREEN\r\n");
    assertFalse(db.get(1).hasFlag(Flag.CONNECTED));
    c.send("connect Wizard potrzebie");
    String login = c.command("think %#").trim();
    assertTrue(login.matches("MOTD FILE\r\n" + LAST_CONNECT + WIZARD_LOOK + "#1"), login);
  }

  @Test
  void outputPrefixAndSuffixWrapEachCommandsOutput() throws IOException {
    start();
    Client c = connectedAs("Wizard", "potrzebie");
    c.send("OUTPUTPREFIX <<");
    c.send("outputsuffix >>");
    // outputsuffix itself is a command when logged in: it gets the prefix, then its own suffix
    assertEquals("<<\r\n>>\r\n<<\r\nhi\r\n>>\r\n<<\r\n", c.command("think hi"));
  }

  @Test
  void commandQuotaThrottlesAFlood() throws IOException {
    start("command_quota_max 2\ntimeslice 3600000\n");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("WHO\nWHO\nWHO");
    c.readUntil("maximum.\r\n");
    c.readUntil("maximum.\r\n");
    c.socket.setSoTimeout(500);
    assertFalse(c.closed());
    assertFalse(c.rest().contains("maximum."));
  }

  @Test
  void aconnectAndAdisconnectAreQueuedWithTheReason() throws IOException {
    start("starting_money 100\n"); // queueing costs a deposit
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Newbie secret");
    c.sync();
    wizard.command("@aconnect *newbie=@pemit #1=hello from %n");
    wizard.command("@adisconnect *newbie=@pemit #1=bye from %n: %0");
    c.send("QUIT");
    assertTrue(c.closed());
    wizard.readUntil("bye from Newbie: quit\r\n");
    Client again = connectedAs("Newbie", "secret");
    wizard.readUntil("hello from Newbie\r\n");
    again.send("QUIT");
    assertTrue(again.closed());
  }

  @Test
  void startupAttributesRunWhenTheServerStarts() throws IOException {
    start(
        "",
        database -> {
          MushObject thing =
              TestGames.object(2, "Starter", ObjectType.THING, 1).setLocation(DbRef.of(0));
          database.add(thing);
          thing.setAttribute(BuiltinAttributes.STARTUP, AttributeValue.of("&ran me=yes"));
        });
    Client wizard = connectedAs("Wizard", "potrzebie");
    assertEquals("yes", wizard.command("think [get(#2/ran)]").trim());
  }

  @Test
  void disabledLoginsTurnAwayAllButWizardsWithTheDownScreen() throws IOException {
    start("down_motd_message Back soon\n");
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client newbie = client();
    newbie.readUntil("CONNECT SCREEN\r\n");
    newbie.send("create Newbie secret");
    newbie.sync();
    newbie.send("QUIT");
    assertTrue(newbie.closed());
    wizard.sync();
    assertEquals("Disabled.\r\n", wizard.command("@disable logins"));

    Client again = client();
    again.readUntil("CONNECT SCREEN\r\n");
    again.send("connect Newbie secret");
    assertTrue(again.closed());
    assertEquals("DOWN SCREEN\r\nBack soon\r\n", again.rest());

    Client creator = client();
    creator.readUntil("CONNECT SCREEN\r\n");
    creator.send("create Other secret");
    assertTrue(creator.closed());
    assertEquals("DOWN SCREEN\r\nBack soon\r\n", creator.rest());

    Client second = client();
    second.readUntil("CONNECT SCREEN\r\n");
    second.send("connect Wizard potrzebie");
    assertTrue(second.sync().contains("*** Logins are disabled.\r\n"));
    wizard.command("@enable logins");
    assertEquals("#2", connectedAs("Newbie", "secret").command("think %#").trim());
  }

  @Test
  void bootAndToadCloseTheVictimsConnections() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client newbie = client();
    newbie.readUntil("CONNECT SCREEN\r\n");
    newbie.send("create Newbie secret");
    newbie.sync();
    wizard.sync();
    assertEquals(
        "You booted Newbie off!\r\nNewbie has disconnected.\r\n1 connection closed.\r\n",
        wizard.command("@boot *Newbie"));
    assertTrue(newbie.closed());
    assertEquals("Wizard gently shows you the door.\r\nBYE\r\n", newbie.rest());

    Client again = connectedAs("Newbie", "secret");
    wizard.sync();
    String toaded = wizard.command("@toad *Newbie");
    assertTrue(toaded.startsWith("You toaded Newbie! (1 objects @chowned)\r\n"), toaded);
    assertTrue(toaded.endsWith("1 connection closed.\r\n"), toaded);
    assertTrue(again.closed());
    assertTrue(again.rest().startsWith("You have been turned into a slimy toad!\r\n"));
  }

  @Test
  void motdMessagesAndFilesReachConnections() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    assertEquals("Set: MOTD.\r\n", wizard.command("@motd Welcome back"));
    assertEquals(
        "----- motd file -----\r\nMOTD FILE\r\n----- wizmotd file -----\r\n"
            + "----- motd messages -----\r\nMOTD: Welcome back\r\nWizard MOTD: \r\n"
            + "Down MOTD: \r\nFull MOTD: \r\n",
        wizard.command("@listmotd"));
    Client newbie = client();
    newbie.readUntil("CONNECT SCREEN\r\n");
    newbie.send("create Newbie secret");
    assertTrue(newbie.sync().contains("MOTD: Welcome back"));
    assertEquals("MOTD FILE\r\nWelcome back\r\n", newbie.command("@listmotd"));
  }

  @Test
  void quittingTakesThePlayerOutOfTheConnectedIndex() throws IOException {
    start();
    Client c = connectedAs("Wizard", "potrzebie");
    assertTrue(db.connectedPlayers().contains(db.get(DbRef.of(1))));
    c.send("QUIT");
    assertTrue(c.closed());
    assertEquals("BYE\r\n", c.rest());
    assertTrue(db.connectedPlayers().isEmpty());
  }

  @Test
  void aPuebloClientGetsHtmlAsTheOracleSendsIt() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("PUEBLOCLIENT 2.50");
    assertEquals(
        "</xch_mudtext><img xch_mode=html><tt>\r\n<HTML SCREEN>\r\n",
        c.readUntil("<HTML SCREEN>\r\n"));
    c.send("connect Wizard potrzebie");
    c.sync();
    assertTrue(db.get(1).hasFlag(Flag.HTML));
    // WHO in <pre>, ordinary messages escaped, HTML messages as they are, without a line ending
    String who = c.command("WHO");
    assertTrue(who.startsWith("<pre>Player Name"), who);
    assertTrue(who.endsWith("maximum.\r\n</pre>"), who);
    assertEquals("You say &quot;&lt;b&gt;&quot;\r\n", c.command("say <b>"));
    assertEquals("<i>x</i>", c.command("@emit/html <i>x</i>"));
    c.send("QUIT");
    assertTrue(c.closed());
    assertFalse(db.get(1).hasFlag(Flag.HTML));
  }

  @Test
  void receiveAssemblesLinesLikeProcessInput() {
    Descriptor d = new Descriptor(null, null, "test", 1, 16384);
    // backspace takes back a character, CR vanishes; a command sees only printable ASCII, so 8-bit
    // bytes vanish and an empty line is none -- both stay queued for a line capture (@script)
    byte[] in = {'a', 'b', 8, 'c', '\r', '\n', '\n', (byte) 0xe9, 'x', 127, 'y', '\n'};
    d.receive(in, in.length);
    assertEquals("ac", d.nextLine());
    assertEquals("", d.nextLine());
    String last = d.nextLine();
    assertEquals(2, last.length());
    assertEquals("y", Descriptor.printable(last));
    assertNull(d.nextLine());
    assertEquals(0, d.inputSize);
  }

  @Test
  void doingSetsTheWhoTextOfEveryConnectionAndTheHeader() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    assertEquals("Set.\r\n", wizard.command("@doing Busy coding"));
    assertEquals("Busy coding\r\n", wizard.command("think [doing(me)]"));
    assertEquals("Set.\r\n", wizard.command("@doing/header Status"));
    assertEquals("Poll: Status\r\n", wizard.command("@doing/poll"));
    String doing = wizard.command("DOING");
    assertTrue(doing.startsWith("Player Name        On For Idle   Status\r\n"), doing);
    assertTrue(doing.contains("Busy coding\r\n"), doing);
    // 40 characters fit; the rest is lost, with a warning
    assertEquals(
        "Warning: 5 characters lost.\r\nSet.\r\n", wizard.command("@doing " + "x".repeat(45)));
    assertEquals("x".repeat(40) + "\r\n", wizard.command("think [doing(me)]"));
    // only those who may poll set the header; an empty one restores Doing
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Mortal pw");
    c.sync();
    assertEquals("Permission denied.\r\n", c.command("@doing/header Mine"));
    wizard.sync();
    assertEquals("Set.\r\n", wizard.command("@doing/header"));
    assertEquals("Poll: Doing\r\n", c.command("@doing/poll"));
    assertEquals("x".repeat(40) + "\r\n", c.command("think [doing(Wizard)]"));
    assertEquals("<>\r\n", c.command("think <[doing(Nobody)]>"));
  }

  @Test
  void loginsAreRecordedAndShownByLast() throws IOException {
    start();
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect Wizard wrong");
    c.readUntil(GameServer.CONNECT_FAIL);
    c.send("connect Wizard potrzebie");
    String login = c.sync();
    assertTrue(
        login.contains(
            "**** 1 failed connect since your last successful connect. ****\r\n"
                + "Most recent attempt was from 127.0.0.1 on "),
        login);
    String last = c.command("@last");
    assertTrue(
        last.matches(
            "Total successful connects: 1\r\n"
                + "     From: 127\\.0\\.0\\.1   On: [^\r]+\r\n"
                + "Total failed connects: 1\r\n"
                + "     From: 127\\.0\\.0\\.1   On: [^\r]+\r\n"),
        last);
    assertEquals("127.0.0.1\r\n", c.command("think [get(me/lastsite)]"));
    // the next login reports the last one, and no failures any more
    Client again = client();
    again.readUntil("CONNECT SCREEN\r\n");
    again.send("connect Wizard potrzebie");
    String second = again.sync();
    assertTrue(second.matches("MOTD FILE\r\n" + LAST_CONNECT + WIZARD_LOOK), second);
    assertEquals("I couldn't find that player.\r\n", again.command("@last Nobody"));
  }

  @Test
  void wallReachesEveryConnectedPlayer() throws IOException {
    start();
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Listener pw");
    c.sync();
    wizard.sync();
    assertEquals(
        "Announcement: Wizard shouts \"Hello all\"\r\n", wizard.command("@wall Hello all"));
    assertEquals("Announcement: Wizard shouts \"Hello all\"\r\n", c.sync());
    wizard.command("@wall/wizard/emit Wizards only");
    assertEquals("", c.sync());
    assertEquals("Permission denied.\r\n", c.command("@wall Me too"));
  }

  @Test
  void pagesReachConnectedPlayersAndAwayMessagesAnswerForOthers() throws IOException {
    start(
        "page_cost 0\n",
        database -> {
          MushObject sleeper = Players.create(database, "Sleeper", "pw", false, message -> {});
          sleeper.setAttribute(BuiltinAttributes.AWAY, "Gone for [add(1,1)] days");
        });
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Pager pw");
    c.sync();
    wizard.sync();
    wizard.command("@idle me=Busy, %n");
    // a page that reaches no one leaves no one to repage
    assertEquals(
        "Away message from Sleeper: Gone for 2 days\r\nNo one to page.\r\n",
        c.command("page Sleeper=hi"));
    assertEquals("You have not paged anyone.\r\n", c.command("page"));
    assertEquals(
        "Idle message from Wizard: Busy, Pager\r\nYou paged Wizard with 'hi'.\r\n",
        c.command("page Wizard=hi"));
    String heard = wizard.sync();
    assertTrue(
        heard.matches("Pager pages: hi\r\n\\[\\d+:\\d\\d\\] Idle message sent to Pager\\.\r\n"),
        heard);
    // a bare message repages the last ones; a bare page says who they were
    assertEquals("You last paged Wizard.\r\n", c.command("page"));
    assertTrue(c.command("page :waves").endsWith("Long distance to Wizard: Pager waves\r\n"));
    assertTrue(wizard.sync().startsWith("From afar, Pager waves\r\n"));
  }

  @Test
  void dumpAndShutdownSaveTheDatabase() throws Exception {
    MemoryStore store = new MemoryStore();
    CompletableFuture<Persistence> persistence = new CompletableFuture<>();
    start(
        "dump_message Saving...\npostdump_message Saved.\n",
        database -> {
          persistence.complete(new Persistence(database, store));
          database.setDumps(persistence.join());
        });
    Client wizard = connectedAs("Wizard", "potrzebie");
    wizard.command("@create Widget");
    assertEquals("Dumping...\r\nSaving...\r\nSaved.\r\n", wizard.command("@dump"));
    // it's written on another thread
    CompletableFuture<Boolean> dumped = new CompletableFuture<>();
    server.execute(() -> dumped.complete(persistence.join().await()));
    assertTrue(dumped.get(5, TimeUnit.SECONDS));
    assertEquals(1, store.saves());
    assertEquals("Widget", store.objects().get(2).name());
    wizard.send("@shutdown");
    assertEquals(
        "GAME: Shutdown by Wizard\r\nGoing down - Bye\r\nBYE\r\n", wizard.readUntil("BYE\r\n"));
    thread.join(5000);
    assertFalse(thread.isAlive());
  }

  // --- guests and sites ------------------------------------------------------------------------

  private static final String GUESTS = "guest_char_num 2\nguest_starting_room 3\nnumber_guests 2\n";

  /** The prototype guest #2 (money, a kept and a stripped flag, a description) and room #3. */
  private static void guestWorld(Database database) {
    MushObject proto =
        TestGames.object(2, "Proto", ObjectType.PLAYER, 2)
            .setPennies(7)
            .addFlag(Flag.TERSE)
            .addFlag(Flag.WIZARD);
    database.add(proto);
    proto.setAttribute(BuiltinAttributes.DESC, "A guest.");
    database.add(TestGames.object(3, "Lobby", ObjectType.ROOM, 1));
  }

  private Client guest(String expect) throws IOException {
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect guest");
    c.readUntil(expect);
    return c;
  }

  @Test
  void guestsAreMadeFromThePrototypeAndRecycled() throws Exception {
    start(GUESTS, GameServerTest::guestWorld);
    Client first = guest("GUEST FILE\r\n");
    first.sync();
    MushObject guest1 = db.playerByName("Guest1");
    assertTrue(guest1.hasPower(Power.GUEST));
    assertEquals(DbRef.of(3), guest1.getLocation());
    assertEquals(7, guest1.getPennies());
    assertTrue(guest1.hasFlag(Flag.TERSE));
    assertFalse(guest1.hasFlag(Flag.WIZARD));
    assertEquals("A guest.", guest1.getAttribute(BuiltinAttributes.DESC).text());
    String self = "#" + guest1.getDbRef().number();
    assertTrue(guest1.getAttribute(BuiltinAttributes.LOCK).text().contains(self));
    assertTrue(guest1.getAttribute(BuiltinAttributes.LENTER).text().contains(self));
    assertTrue(Players.checkPassword(guest1, "Guest"));

    Client second = guest("GUEST FILE\r\n");
    second.sync();
    assertTrue(db.playerByName("Guest2").hasPower(Power.GUEST));

    first.send("QUIT");
    assertTrue(first.closed());
    assertTrue(guest1.hasFlag(Flag.DARK));
    // the next guest's login destroys the disconnected one and takes its name
    Client third = guest("GUEST FILE\r\n");
    third.sync();
    assertEquals(ObjectType.GARBAGE, guest1.getType());
    MushObject again = db.playerByName("Guest1");
    assertTrue(again != guest1 && again.hasPower(Power.GUEST));

    Client fourth = client();
    fourth.readUntil("CONNECT SCREEN\r\n");
    fourth.send("connect Guest");
    assertEquals(
        "GAME: All guest ID's are busy, please try again later.\n"
            + "All guests are tied up, please try again later.\n",
        fourth.readUntil("again later.\n" + "All guests are tied up, please try again later.\n"));
    assertFalse(fourth.closed());
  }

  @Test
  void noGuestsFromAGuestSiteButPlayersStillConnect() throws Exception {
    start(GUESTS + "guest_site 127.0.0.1/32\n", GameServerTest::guestWorld);
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect guest");
    c.readUntil("BADSITE SCREEN\r\n");
    assertTrue(c.closed());
    Client wizard = connectedAs("Wizard", Players.MINIMAL_GOD_PASSWORD);
    assertTrue(wizard.command("WHO").contains("G127.0.0.1"));
  }

  @Test
  void aForbiddenSiteGetsTheBadsiteScreenAndIsClosed() throws Exception {
    start("forbid_site 127.0.0.0/8\n");
    Client c = client();
    assertTrue(c.closed());
    assertEquals("BADSITE SCREEN\r\n", c.rest());
  }

  @Test
  void aRegistrationSiteCannotCreate() throws Exception {
    start("register_site 127.0.0.1/32\n");
    Client c = client();
    c.readUntil("REGISTER SCREEN\r\n");
    c.send("create Newbie secret");
    c.readUntil("CREATE REGISTER\r\n");
    assertNull(db.playerByName("Newbie"));
    assertFalse(c.closed());
  }

  @Test
  void wizardsHearOfSuspectSites() throws Exception {
    start("suspect_site 127.0.0.1/32\n");
    Client wizard = connectedAs("Wizard", Players.MINIMAL_GOD_PASSWORD);
    Client newbie = client();
    newbie.readUntil("CONNECT SCREEN\r\n");
    newbie.send("create Newbie secret");
    newbie.sync();
    assertTrue(wizard.sync().contains("[Suspect site: 127.0.0.1] Newbie has connected.\r\n"));
    assertTrue(wizard.command("WHO").contains("+127.0.0.1"));
    newbie.send("QUIT");
    assertTrue(newbie.closed());
    assertTrue(wizard.sync().contains("[Suspect site: 127.0.0.1] Newbie has disconnected.\r\n"));
  }

  @Test
  void readcacheReportsTheFiles() throws Exception {
    start();
    Client wizard = connectedAs("Wizard", Players.MINIMAL_GOD_PASSWORD);
    assertEquals(
        "Indexed file cache updated.\r\n"
            + "File sizes: Conn...16  Conn/Badsite...16  Conn/Down...13  Conn/Full...13"
            + "  Conn/Guest...12  Conn/Reg...17  Crea/Newuser...10  Crea/RegFail...17"
            + "  Motd...11  Wizmotd...-1  Quit...5  Conn/Html...15\r\n",
        wizard.command("@readcache"));
  }

  /** {@code @program}'s prompt: {@code "> "} and telnet's GOAHEAD. */
  private static final String PROMPT = "> \377\371";

  @Test
  void programFunctionStartsAProgramOnlyWithItsPatch() throws IOException {
    Client[] both = programSetup("program_function yes\n");
    assertEquals("<>\r\n", both[0].command("think <[program(Newbie,me/va:Well?)]>"));
    assertEquals("Well?\r\n" + PROMPT, both[1].readUntil(PROMPT));
    both[1].send("fine");
    assertEquals("<fine> for #1 by #2 with \r\n", both[1].readUntil("\r\n"));
    assertEquals("No such player.\r\n<>\r\n", both[0].command("think <[program(here,me/va)]>"));
  }

  /** A quiet server's timers still run: nothing is typed after the clock moves. */
  @Test
  void idleConnectionsAreEndedOnAQuietServer() throws IOException {
    AtomicInteger waited = new AtomicInteger();
    start(
        "idle_timeout 100\nidle_wiz_dark yes\n",
        database -> database.setClock(movable(database.clock(), waited)));
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client mortal = client();
    mortal.readUntil("CONNECT SCREEN\r\n");
    mortal.send("create Newbie secret");
    mortal.sync();
    Client nobody = client();
    nobody.readUntil("CONNECT SCREEN\r\n");
    waited.set(200);
    assertTrue(mortal.closed());
    assertEquals("*** Inactivity Timeout ***\r\nBYE\r\n", mortal.rest());
    assertTrue(nobody.closed());
    assertEquals("*** Login Timeout ***\r\n", nobody.rest());
    // the wizard went DARK, which another connection sees in WHO and typing undoes
    Client second = connectedAs("Wizard", "potrzebie");
    assertTrue(
        Pattern.compile("Wizard +\\S+ +3md").matcher(second.command("WHO")).find(),
        "an idle wizard is marked d");
    assertEquals("1\r\n", second.command("think hasflag(me,dark)"));
    wizard.sync();
    assertEquals("0\r\n", second.command("think hasflag(me,dark)"));
  }

  private static Clock movable(Clock clock, AtomicInteger seconds) {
    return new Clock() {
      @Override
      public ZoneId getZone() {
        return clock.getZone();
      }

      @Override
      public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException();
      }

      @Override
      public Instant instant() {
        return clock.instant().plusSeconds(seconds.get());
      }
    };
  }

  @Test
  void programFunctionIsUnknownOnVanilla() throws IOException {
    Client[] both = programSetup();
    assertEquals("program(a,b)\r\n", both[0].command("think program(a,b)"));
  }

  private Client[] programSetup() throws IOException {
    return programSetup("");
  }

  /** Wizard #1 with a program in VA, and the connected player it's for. */
  private Client[] programSetup(String conf) throws IOException {
    start(conf);
    Client wizard = connectedAs("Wizard", "potrzebie");
    Client c = client();
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("create Newbie secret");
    c.sync();
    wizard.sync();
    wizard.command("@va me=@pemit %#=<%0> for %! by %# with %q0");
    return new Client[] {wizard, c};
  }

  @Test
  void programTakesThePlayersNextLine() throws IOException {
    Client[] both = programSetup();
    Client wizard = both[0];
    Client c = both[1];
    assertEquals("", wizard.command("@program [setq(0,reg)]Newbie=me/va:Well?"));
    assertEquals("Well?\r\n" + PROMPT, c.readUntil(PROMPT));
    assertEquals("#1\r\n", wizard.command("think programmer(Newbie)"));
    c.send("say hi, all");
    assertEquals("<say hi, all> for #1 by #2 with reg\r\n", c.readUntil("reg\r\n"));
    assertEquals("#-1\r\n", wizard.command("think programmer(Newbie)"));
    assertNull(db.get(2).getAttribute(BuiltinAttributes.PROGCMD));
    assertEquals("You say \"done\"\r\n", c.command("say done"));
  }

  @Test
  void aPipedLineIsACommandAndQuitprogramEndsTheProgram() throws IOException {
    Client[] both = programSetup();
    Client wizard = both[0];
    Client c = both[1];
    wizard.command("@program Newbie=me/va");
    assertEquals(PROMPT, c.readUntil(PROMPT));
    assertEquals("Input already pending.\r\n", wizard.command("@program Newbie=me/va"));
    c.send("|think piped");
    assertEquals("piped\r\n" + PROMPT, c.readUntil(PROMPT));
    c.send("|");
    c.readUntil(PROMPT);
    c.send("|@quitprogram");
    assertEquals(
        "@program cleared.\r\nYour @program has been terminated.\r\n",
        c.readUntil("terminated.\r\n"));
    assertEquals("", c.sync());
    assertEquals("Player is not in an @program.\r\n", c.command("@quitprogram"));
    wizard.command("@program Newbie=me/va");
    assertEquals("@program cleared.\r\n", wizard.command("@quitprogram Newbie"));
    c.readUntil("terminated.\r\n");
    assertEquals("", c.sync());
  }

  @Test
  void aProgramCoversNewConnectionsAndEndsWithTheLast() throws IOException {
    Client[] both = programSetup();
    Client wizard = both[0];
    Client c = both[1];
    wizard.command("@program Newbie=me/va");
    c.readUntil(PROMPT);
    Client second = client();
    second.readUntil("CONNECT SCREEN\r\n");
    second.send("connect Newbie secret");
    second.readUntil(PROMPT);
    // QUIT ends the player's newest connection active this second
    second.send("|QUIT");
    assertTrue(second.closed());
    assertTrue(wizard.command("think programmer(Newbie)").endsWith("#1\r\n"));
    c.send("|LOGOUT");
    c.readUntil("CONNECT SCREEN\r\n");
    c.send("connect Newbie secret");
    // an ordinary command again, so the sentinel comes back
    assertFalse(c.sync().contains(PROMPT));
    assertNull(db.get(2).getAttribute(BuiltinAttributes.PROGCMD));
  }

  @Test
  void aNobleedPlayerGetsWhiteAfterEveryReturnToNormal() throws Exception {
    start("logout_cmd_alias w who\n");
    Client wiz = connectedAs("Wizard", "potrzebie");
    String line = "think [ansi(r,red)] x";
    assertEquals("red x\r\n", wiz.command(line));
    wiz.command("@set me=nobleed");
    assertEquals("red x\r\n", wiz.command(line));
    wiz.command("@set me=ansi");
    assertEquals("\033[31mred\033[0m\033[37m x\r\n", wiz.command(line));
    assertEquals("plain\r\n", wiz.command("think plain"));
    wiz.command("@set me=!nobleed");
    assertEquals("\033[31mred\033[0m x\r\n", wiz.command(line));
  }

  @Test
  void aLoggedOutCommandAliasWorksBeforeLogin() throws Exception {
    start("logout_cmd_alias w who\n");
    Client client = client();
    client.readUntil("CONNECT SCREEN\r\n");
    client.send("W");
    client.readUntil("0 Players logged in");
  }

  @Test
  void fixAnsiSendsTheEndOfAnsiAsAReset() throws Exception {
    start("fix_ansi yes\n");
    Client wiz = connectedAs("Wizard", "potrzebie");
    wiz.command("think [set(me,note:[ansi(hw,L17)] rest)]");
    wiz.command("@set me=ansi");
    assertEquals("\033[1;37mL17\033[0m rest\r\n", wiz.command("think [get(me/note)]"));
    assertTrue(wiz.command("@decompile me/note").contains("\033[1;37mL17\033[0m rest"));
    wiz.command("@set me=nobleed");
    assertEquals("\033[1;37mL17\033[0m\033[37m rest\r\n", wiz.command("think [get(me/note)]"));
    wiz.command("@set me=!ansi");
    assertEquals("L17 rest\r\n", wiz.command("think [get(me/note)]"));
  }
}
