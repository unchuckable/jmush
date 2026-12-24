package com.github.unchuckable.jmush.lua;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.TextFiles;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Lua end to end: a server with the module, a wizard and a mortal on sockets. */
class LuaModuleTest {

  @TempDir Path dir;

  private final List<Socket> sockets = new ArrayList<>();
  private final AtomicInteger sentinels = new AtomicInteger();
  private Database db;
  private GameServer server;
  private Thread thread;
  private int port;
  private Client god;
  private Client alice;

  @BeforeEach
  void start() throws IOException {
    MushConfig config =
        TestGames.config(
            dir,
            "lua_library 3\nlua_time_limit 30000\ncommand_quota_max 1000000\ncommand_quota_increment 1000000\n");
    db = new Database(config);
    Players.makeMinimal(db);
    MushObject mortal = TestGames.player(db, "Alice");
    mortal.setPennies(10000);
    Game game = Game.assemble(db, List.of(new LuaModule()));
    server = new GameServer(game.processor(), TextFiles.none());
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
    god = new Client("Wizard", "potrzebie");
    alice = new Client("Alice", "secret");
  }

  @AfterEach
  void stop() throws Exception {
    for (Socket s : sockets) {
      s.close();
    }
    server.shutdown();
    thread.join(5000);
  }

  private final class Client {
    private final InputStream in;
    private final OutputStream out;
    private final StringBuilder pending = new StringBuilder();

    Client(String name, String password) throws IOException {
      Socket socket = new Socket("127.0.0.1", port);
      sockets.add(socket);
      socket.setSoTimeout(5000);
      in = socket.getInputStream();
      out = socket.getOutputStream();
      send("connect " + name + " " + password);
      sync();
    }

    void send(String line) throws IOException {
      out.write((line + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
    }

    /** Everything received until a think sentinel comes back, without it. */
    String sync() throws IOException {
      String marker = "SYNC-" + sentinels.incrementAndGet() + "\r\n";
      send("think " + marker.strip());
      byte[] buf = new byte[4096];
      while (pending.indexOf(marker) < 0) {
        int n = in.read(buf);
        if (n < 0) {
          throw new IOException("closed; got: " + pending);
        }
        pending.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
      }
      String got = pending.substring(0, pending.indexOf(marker));
      pending.delete(0, got.length() + marker.length());
      return got;
    }

    String command(String line) throws IOException {
      send(line);
      return sync();
    }

    /** What a command says, without its last line end. */
    String said(String line) throws IOException {
      return command(line).stripTrailing();
    }

    String upload(String target, String... lines) throws IOException {
      send("@script " + target + "=lua");
      for (String line : lines) {
        send(line);
      }
      send(".");
      return sync();
    }
  }

  /** A new thing of {@code owner}'s: its dbref. */
  private String thing(Client owner, String name) throws IOException {
    owner.command("@create " + name);
    return owner.said("think num(" + name + ")");
  }

  /** A script on a new thing: {@code #n/MOD}. */
  private String module(Client owner, String name, String... lines) throws IOException {
    String object = thing(owner, name);
    String told = owner.upload(object + "/MOD", lines);
    assertTrue(told.contains("Script saved"), told);
    return object + "/MOD";
  }

  private static String objectOf(String mod) {
    return mod.substring(0, mod.indexOf('/'));
  }

  @Test
  void uploadedScriptsRunAndKeepTheirText() throws IOException {
    String box = thing(god, "Box");
    String told =
        god.upload(
            box + "/MOD",
            "local M = {}",
            "",
            "function M.greet(who)",
            "\treturn \"hi \" .. who .. \" from \" .. mush.executor",
            "end",
            "local dots = [[",
            "..",
            "]]",
            "function M.dots() return dots end",
            "return M");
    assertTrue(told.contains("Script saved: 10 lines"), told);
    assertEquals("hi Bo from " + box, god.said("think lua(" + box + "/mod,greet,Bo)"));

    String examined = god.command("examine " + box + "/mod");
    assertTrue(examined.contains("MOD [S lua]:"), examined);
    assertTrue(examined.contains("\r\n\r\nfunction M.greet(who)\r\n\treturn"), examined);

    String decompiled = god.command("@decompile " + box + "/mod");
    String upload = decompiled.substring(decompiled.indexOf("@script"));
    assertTrue(upload.startsWith("@script Box/MOD=lua\r\nlocal M = {}\r\n\r\n"), decompiled);
    assertTrue(decompiled.contains("\r\n..\r\n]]"), decompiled);
    // what @decompile says can be typed back
    String before = god.said("think get(" + box + "/mod)");
    god.command("&mod " + box);
    for (String line : upload.stripTrailing().replace("Box/", box + "/").split("\r\n")) {
      god.send(line);
    }
    String again = god.sync();
    assertTrue(again.contains("Script saved"), again);
    assertEquals(before, god.said("think get(" + box + "/mod)"));
  }

  @Test
  void theTextIsNotTheSourceAndCannotBeOverwritten() throws IOException {
    String mod = module(god, "Box", "return { f = function() return 'x' end }");
    String object = objectOf(mod);
    String text = god.said("think get(" + mod + ")");
    assertTrue(text.startsWith("lua:1:"), text);
    assertEquals(text, god.said("think u(" + mod + ")"));
    assertTrue(god.command("&mod " + object + "=oops").contains("That is a script"));
    assertTrue(god.command("@edit " + mod + "=lua,x").contains("That is a script"));
    assertEquals("#-1 THAT IS A SCRIPT", god.said("think set(" + object + ",mod:oops)"));
    assertEquals(text, god.said("think get(" + mod + ")"));
    god.command("@cpattr " + mod + "=" + object + "/copy");
    assertEquals("x", god.said("think lua(" + object + "/copy,f)"));
    god.command("@clone " + object + "=Copied");
    assertEquals("x", god.said("think lua(num(Copied)/mod,f)"));
    god.command("&mod " + object);
    assertEquals("#-1 LUA ERROR: no such script", god.said("think lua(" + mod + ",f)"));
  }

  @Test
  void badUploadsChangeNothingAndRunNothing() throws IOException {
    String mod = module(god, "Box", "return { f = function() return 'old' end }");
    String told = god.upload(mod, "return {", "say leaked");
    assertTrue(told.contains("Script not saved: "), told);
    assertFalse(told.contains("You say"), told);
    assertEquals("old", god.said("think lua(" + mod + ",f)"));
    told = god.upload("#999/mod", "say leaked", "\"leaked");
    assertTrue(told.contains("Upload ignored."), told);
    assertFalse(told.contains("You say"), told);
    told = god.upload(mod, "return 'caf" + (char) 0xe9 + "'");
    assertTrue(told.contains("isn't ASCII"), told);
    god.send("@script " + mod + "=lua");
    god.send("say leaked");
    told = god.command(".abort");
    assertTrue(told.contains("Upload abandoned."), told);
    assertFalse(told.contains("You say"), told);
    told = god.command("@force me=@script " + mod + "=lua") + god.sync();
    assertTrue(told.contains("Only a connected"), told);
  }

  @Test
  void callingNeedsReadingAndPrivateFunctionsStayPrivate() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "return { who = function() return mush.executor end,",
            "  _hidden = function() return 'no' end }");
    assertEquals("#-1 LUA ERROR: no such script", alice.said("think lua(" + mod + ",who)"));
    god.command("@set " + mod + "=visual");
    assertEquals(objectOf(mod), alice.said("think lua(" + mod + ",who)"));
    assertEquals("#-1 LUA ERROR: no such function", god.said("think lua(" + mod + ",_hidden)"));
  }

  @Test
  void requireLoadsFromThoseInControlOnly() throws IOException {
    String mine = module(alice, "Toy", "return { n = function() return mush.executor end }");
    alice.command("@set " + mine + "=visual");
    String bad =
        module(god, "User", "return { f = function() return require('" + mine + "').n() end }");
    String refused = god.said("think lua(" + bad + ",f)");
    assertTrue(refused.contains("doesn't control"), refused);
    String lib = module(god, "Lib", "return { n = function() return mush.executor end }");
    god.command("@set " + lib + "=visual");
    String user =
        module(alice, "Mine", "return { f = function() return require('" + lib + "').n() end }");
    // the library runs as whoever required it
    assertEquals(objectOf(user), alice.said("think lua(" + user + ",f)"));
  }

  @Test
  void limitsCannotBeCaughtOrDodged() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "local M = {}",
            "function M.loop() while true do pcall(function() while true do end end) end end",
            "function M.co() while true do coroutine.resume(coroutine.create(M.loop)) end end",
            "function M.memory() local s = 'x' while true do s = s .. s end end",
            "function M.hoard() local t = {} while true do t[#t+1] = {} end end",
            "function M.glue() local t = {} for i = 1, 99 do t[i] = string.rep('x', 100000) end",
            "  return table.concat(t) end",
            "function M.rep() return string.rep('x', 1e9) end",
            "function M.pattern() return string.find(string.rep('a', 5000), '.-.-.-.-b$') end",
            "function M.insert()",
            "  table.insert(setmetatable({}, {__len = function() return 1e9 end}), 1, 'x') end",
            "function M.deep() return mush.fn.lua(mush.executor .. '/MOD', 'deep') end",
            "function M.fine() return 'fine' end",
            "return M");
    assertEquals(
        "#-1 LUA ERROR: instruction limit exceeded", god.said("think lua(" + mod + ",loop)"));
    // the slot's budget is spent for every later call in it; the next slot's is new
    assertEquals(
        "#-1 LUA ERROR: instruction limit exceeded|#-1 LUA ERROR: instruction limit exceeded",
        god.said("think lua(" + mod + ",loop)|[lua(" + mod + ",fine)]"));
    assertEquals("fine", god.said("think lua(" + mod + ",fine)"));
    for (String function : List.of("co", "pattern", "insert", "memory", "hoard")) {
      String told = god.said("think lua(" + mod + "," + function + ")");
      assertTrue(told.contains("limit exceeded"), function + ": " + told);
    }
    assertTrue(god.said("think lua(" + mod + ",rep)").contains("too large"));
    assertTrue(god.said("think lua(" + mod + ",glue)").contains("too large"));
    String deep = god.said("think lua(" + mod + ",deep)");
    assertTrue(deep.contains("too many nested"), deep);
  }

  @Test
  void insertRemoveAndMove() throws IOException {
    String mod =
        module(
            god,
            "Shift",
            "local M = {}",
            "function M.f() local t = {1, 2, 3} table.insert(t, 4) table.insert(t, 1, 0)",
            "  local first = table.remove(t, 1) local last = table.remove(t)",
            "  table.move(t, 1, 3, 2)",
            "  return first .. ' ' .. last .. ' ' .. table.concat(t, ',') end",
            "function M.bad() table.insert({}, 5, 'x') end",
            "function M.huge() table.move({}, 1, 1000000000, 2) end",
            "return M");
    assertEquals("0 4 1,1,2,3", god.said("think lua(" + mod + ",f)"));
    assertTrue(god.said("think lua(" + mod + ",bad)").contains("out of bounds"));
    assertTrue(god.said("think lua(" + mod + ",huge)").contains("limit exceeded"));
  }

  @Test
  void noFunctionRunsCodeGivenAsData() throws IOException {
    String mod =
        module(
            god,
            "Probe",
            "local M = {}",
            "function M.run(name) local f = mush.fn[name] if not f then return end",
            "  local p = 'pemit(#1,PWNED ' .. name .. ')'",
            "  for _, v in ipairs({'[' .. p .. ']', '0[' .. p .. ']', 'x [' .. p .. ']', p}) do",
            "    for n = 1, 4 do local a = {} for i = 1, n do a[i] = v end pcall(f, table.unpack(a))",
            "      if n > 1 then a[1] = 'me' pcall(f, table.unpack(a)) end end",
            "  end end",
            "return M");
    List<String> ran = new ArrayList<>();
    for (var provider : BuiltinFunctions.providers()) {
      for (var method : provider.getDeclaredMethods()) {
        MushFunction function = method.getAnnotation(MushFunction.class);
        if (function != null
            && (god.command("think lua(" + mod + ",run," + function.name() + ")") + god.sync())
                .contains("PWNED")) {
          ran.add(function.name());
        }
      }
    }
    assertEquals(List.of(), ran);
  }

  @Test
  void evaluatingFunctionsStayHiddenAfterFunctionAccess() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "return { f = function() mush.fn.add(1, 1) local had = mush.fn.s",
            "  return tostring(had) end }");
    assertEquals("nil", god.said("think lua(" + mod + ",f)"));
    god.command("@admin function_access=s wizard");
    assertEquals("nil", god.said("think lua(" + mod + ",f)"));
  }

  @Test
  void whatScriptsStoreFitsWhatMushcodeHolds() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "return { f = function()",
            "  mush.fn.set(mush.executor, 'BIG:' .. string.rep('a', 100000))",
            "  mush.fn.set(mush.executor, 'NUL:ab\\0cd') end }");
    god.said("think lua(" + mod + ",f)");
    MushObject box = db.get(Integer.parseInt(objectOf(mod).substring(1)));
    assertTrue(box.getAttribute(db.attributes().lookup("BIG")).text().length() < Lbuf.SIZE);
    assertEquals("ab", box.getAttribute(db.attributes().lookup("NUL")).text());
  }

  @Test
  void refusedCallsRaiseButTextThatLooksLikeOneDoesNot() throws IOException {
    String mod =
        module(
            alice,
            "Errs",
            "local M = {}",
            "local function try(f, ...) local ok, v = pcall(f, ...)",
            "  return (ok and 'value ' or 'error ') .. tostring(v) end",
            "function M.arity() return try(mush.fn.add, 1) end",
            "function M.denied() return try(mush.fn.set, '#1', 'X:1') end",
            "function M.pemit() return try(mush.fn.flags, '#1') end",
            "function M.read() return try(mush.get, '#1', 'ROW') end",
            "function M.stored() mush.set(mush.executor, 'T', '#-1 PERMISSION DENIED')",
            "  return try(mush.get, mush.executor, 'T') end",
            "function M.match() return try(mush.fn.num, 'nothing here') end",
            "function M.nested() return try(mush.fn.lua, mush.executor .. '/MOD', 'none') end",
            "function M.many() for i = 1, 100000 do mush.fn.add(1, 1) end end",
            "return M");
    String arity = alice.command("think lua(" + mod + ",arity)");
    assertTrue(arity.contains("error "), arity);
    String denied = alice.command("think lua(" + mod + ",denied)");
    assertTrue(denied.contains("error "), denied);
    god.command("&row #1=secret");
    // unseeable is empty, as get() has it
    assertEquals("value", alice.said("think lua(" + mod + ",read)").strip());
    assertEquals("value #-1 PERMISSION DENIED", alice.said("think lua(" + mod + ",stored)"));
    assertEquals("value nil", alice.said("think lua(" + mod + ",match)"));
    String nested = alice.command("think lua(" + mod + ",nested)");
    assertTrue(nested.contains("error "), nested);
    assertTrue(alice.said("think lua(" + mod + ",many)").contains("INVOCATION LIMIT"));
  }

  @Test
  void getAndSetTakeTheirPartsLiterally() throws IOException {
    String mod =
        module(
            alice,
            "Keeper",
            "local M = {}",
            "function M.set(obj, name, value) mush.set(obj, name, value) return 'ok' end",
            "function M.get(obj, name) return tostring(mush.get(obj, name)) end",
            "function M.clear(name) mush.set(mush.executor, name) return 'ok' end",
            "return M");
    String me = objectOf(mod);
    alice.command("&secret " + me + "=hidden");
    String call = "think lua(" + mod + ",";
    // no copying of another attribute, whatever the value starts with
    assertEquals("ok", alice.said(call + "set," + me + ",V,_" + me + "/secret)"));
    assertEquals("_" + me + "/secret", alice.said(call + "get," + me + ",V)"));
    // a ':' can't move from the name into the value
    assertTrue(alice.said(call + "set," + me + ",A:b,c)").contains("LUA ERROR"));
    assertEquals("", alice.said(call + "get," + me + ",A)"));
    assertEquals("ok", alice.said(call + "clear,V)"));
    assertEquals("", alice.said(call + "get," + me + ",V)"));
    assertEquals("nil", alice.said(call + "get,nothing here,V)"));
    assertTrue(alice.said(call + "get," + me + "/V,x)").contains("can't contain"));
    // someone else's object, and no 'set' flag or value slips through either
    assertTrue(alice.said(call + "set,#1,V,x)").contains("LUA ERROR"));
    assertTrue(alice.said(call + "set," + me + "/SECRET,V,x)").contains("LUA ERROR"));
    god.sync(); // Alice connecting
    assertEquals("", god.said("think get(#1/V)"));
    god.command("@admin function_access=set wizard");
    assertTrue(alice.said(call + "set," + me + ",V,x)").contains("permission denied"));
  }

  @Test
  void theOwnerIsToldWhereAScriptFailed() throws IOException {
    String mod =
        module(
            alice,
            "Broken",
            "local function inner() local x x.y = 1 end",
            "return { f = function()",
            "  inner() end }");
    String told = alice.command("think lua(" + mod + ",f)") + alice.sync();
    assertTrue(told.contains("script error: "), told);
    assertTrue(told.contains("stack traceback"), told);
  }

  @Test
  void theShippedUtilsLibraryRunsCommands() throws IOException {
    assertEquals("#3", thing(god, "Library"));
    String told =
        god.upload(
            "#3/LIB_UTILS",
            Files.readAllLines(Path.of("scripts/utils.lua")).toArray(String[]::new));
    assertTrue(told.contains("Script saved"), told);
    String mod =
        module(
            alice,
            "Cmds",
            "local u = require('lib/utils')",
            "local M = {}",
            "function M.greet(who) return u.command('Greet', function()",
            "  u.check(who ~= '', 'Say who.')",
            "  u.check(who ~= 'nobody', '%s is not here.', who)",
            "  return 'Hello, ' .. who end) end",
            "function M.quiet() return u.command('Quiet', function() end) end",
            "function M.bug() return u.command('Bug', function() local x x.y = 1 end) end",
            "return M");
    String call = "think lua(" + mod + ",";
    // without heading() and headerr()
    assertEquals("Greet: Hello, Bo", alice.said(call + "greet,Bo)"));
    assertEquals("Greet: nobody is not here.", alice.said(call + "greet,nobody)"));
    String bug = alice.command(call + "bug)") + alice.sync();
    assertTrue(bug.contains("script error: ") && bug.contains("attempt to index"), bug);
    // and with the game's own
    String box = thing(god, "Formats");
    god.command("&H " + box + "=== %0 == %1");
    god.command("&E " + box + "=!! %0 !! %1");
    god.command("@function heading=" + box + "/H");
    god.command("@function headerr=" + box + "/E");
    assertEquals("== Greet == Hello, Bo", alice.said(call + "greet,Bo)"));
    assertEquals("!! Greet !! Say who.", alice.said(call + "greet,)"));
    assertEquals("", alice.said(call + "quiet)").strip());
  }

  @Test
  void sortIsStableAndCounted() throws IOException {
    String mod =
        module(
            god,
            "Sorter",
            "local M = {}",
            "function M.stable() local t = {'b1', 'a1', 'b2', 'a2'}",
            "  table.sort(t, function(a, b) return a:sub(1, 1) < b:sub(1, 1) end)",
            "  return table.concat(t, ' ') end",
            "function M.same() return mush.fn.cat(1/3) == tostring(1/3) end",
            "function M.odd() local t = {3, 1, 2} table.sort(t, function() return true end) return #t end",
            "function M.mixed() table.sort({1, 'a'}) end",
            "function M.long() local t = {} for i = 1, 20000 do t[i] = -i end",
            "  while true do table.sort(t) end end",
            "return M");
    assertEquals("a1 a2 b1 b2", god.said("think lua(" + mod + ",stable)"));
    assertEquals("3", god.said("think lua(" + mod + ",odd)"));
    assertTrue(god.said("think lua(" + mod + ",mixed)").contains("attempt to compare"));
    assertTrue(god.said("think lua(" + mod + ",long)").contains("limit exceeded"));
  }

  /** A script reading by {@code iterAttr} and one reading by {@code lattr} and {@code get}. */
  private String reader(Client owner) throws IOException {
    return module(
        owner,
        "Reader",
        "local M = {}",
        "function M.iter(obj, pattern) local out = {}",
        "  for n, v in mush.iterAttr(obj, pattern) do out[#out+1] = n .. '=' .. v end",
        "  return table.concat(out, ';') end",
        "function M.plain(obj, pattern) local out = {}",
        "  local found, names = pcall(mush.fn.lattr, obj .. '/' .. pattern)",
        "  if not found then return '' end",
        "  for _, n in ipairs(names) do out[#out+1] = n .. '=' .. mush.fn.get(obj .. '/' .. n) end",
        "  return table.concat(out, ';') end",
        "function M.who() return table.concat(mush.names({mush.executor, '#0'}), ',') end",
        "return M");
  }

  @Test
  void iterAttrReadsExactlyWhatLattrAndGetWould() throws IOException {
    god.command("@create Data");
    for (String name : List.of("ROW.SHOWN", "ROW.HIDDEN", "ROW.DARK", "OTHER")) {
      god.command("&" + name + " data=value of " + name);
    }
    god.command("@desc data=far off");
    god.command("@set data/ROW.SHOWN=visual");
    god.command("@set data/ROW.DARK=visual");
    god.command("@set data/ROW.DARK=dark");
    String data = objectOf(god.said("think [num(data)]") + "/X");
    String mine = reader(alice);
    String wizards = reader(god);
    for (String mod : List.of(mine, wizards)) {
      Client by = mod.equals(mine) ? alice : god;
      for (String target : List.of(data, "#1", "me", "here", "nothing", objectOf(mod))) {
        for (String pattern : List.of("*", "ROW.*", "desc", "*pass*")) {
          String args = "," + target + "," + pattern + ")";
          assertEquals(
              by.said("think lua(" + mod + ",plain" + args),
              by.said("think lua(" + mod + ",iter" + args),
              by.equals(alice) ? "Alice " + args : "Wizard " + args);
        }
      }
    }
    // and not simply both empty
    assertEquals(
        // visual outweighs dark
        "ROW.SHOWN=value of ROW.SHOWN;ROW.DARK=value of ROW.DARK",
        alice.said("think lua(" + mine + ",iter," + data + ",ROW.*)"));
    assertTrue(
        god.said("think lua(" + wizards + ",iter," + data + ",ROW.*)").contains("ROW.HIDDEN="));
    assertEquals("Reader,#-1 TOO FAR AWAY TO SEE", alice.said("think lua(" + mine + ",who)"));
  }

  @Test
  void iterAttrIsRefusedWhereLattrOrGetAre() throws IOException {
    String mod = reader(alice);
    alice.command("&row.a " + objectOf(mod) + "=1");
    String call = "think lua(" + mod + ",iter,me,ROW.*)";
    assertEquals("ROW.A=1", alice.said(call));
    for (String function : List.of("get", "lattr")) {
      god.command("@admin function_access=" + function + " wizard");
      assertTrue(alice.said(call).contains("permission denied"), function);
      god.command("@admin function_access=" + function + " !wizard");
      assertEquals("ROW.A=1", alice.said(call));
    }
  }

  @Test
  void iterAttrChecksEachValueWhenItsTurnComesAndIsBounded() throws IOException {
    String mod =
        module(
            god,
            "Loop",
            "local M = {}",
            "function M.clear() local out = {}",
            "  for n, v in mush.iterAttr(mush.executor, 'ROW.*') do",
            "    out[#out+1] = n .. '=' .. v",
            "    mush.fn.set(mush.executor, 'ROW.B:') mush.fn.set(mush.executor, 'ROW.C:3')",
            "  end return table.concat(out, ';') end",
            "function M.forever() while true do mush.iterAttr(mush.executor) end end",
            "return M");
    god.command("&row.a " + objectOf(mod) + "=1");
    god.command("&row.b " + objectOf(mod) + "=2");
    // ROW.B is gone by its turn, ROW.C wasn't there when the loop started
    assertEquals("ROW.A=1;ROW.B=", god.said("think lua(" + mod + ",clear)"));
    String forever = god.said("think lua(" + mod + ",forever)");
    assertTrue(forever.contains("LIMIT EXCEEDED") || forever.contains("limit exceeded"), forever);
  }

  /** A listing function gives what its text splits into. */
  @Test
  void listsAreTheElementsOfTheText() throws IOException {
    String box = thing(god, "Box");
    god.command("@tel " + box + "=here");
    god.command("&ONE " + box + "=needle");
    god.command("&TWO " + box + "=hay");
    String mother = thing(god, "Mother");
    god.command("@parent " + box + "=" + mother);
    god.command("@open out");
    String mod =
        module(
            god,
            "Lister",
            "local M = {}",
            "function M.same(name, ...)",
            "  local list = mush.fn[name](...)",
            "  return #list .. ':' .. tostring(table.concat(list, ' ') == mush.text[name](...))",
            "end",
            "function M.first(name, ...) return mush.fn[name](...)[1] end",
            "function M.own()",
            "  mush.fn.setx('v', 'x') mush.fn.push('b c') mush.fn.push('a')",
            "  local stack = mush.fn.lstack()",
            "  return #mush.fn.lvars() .. #stack .. stack[1] .. '|' .. stack[2]",
            "    .. #mush.fn.lstructures() .. #mush.fn.linstances()",
            "end",
            "return M");
    god.command("@set " + objectOf(mod) + "=WIZARD"); // for ports()
    String call = "think lua(" + mod + ",same,";
    for (String args :
        List.of(
            "lcon,here",
            "xcon,here,1,1",
            "lexits,#0",
            "children," + mother,
            "lparent," + box,
            "lwho",
            "ports,#1",
            "lattr," + box,
            "grep," + box + ",*,needle",
            "grepi," + box + ",*,NEEDLE")) {
      String said = god.said(call + args + ")");
      assertTrue(said.matches("[1-9]\\d*:true"), args + ": " + said);
    }
    assertEquals("0:true", god.said(call + "lattr," + box + "/NOPE*)"));
    assertEquals("0:true", god.said(call + "xcon,here,0,1)"));
    assertEquals("0:true", god.said(call + "ports,Nobody)"));
    assertEquals("ONE", god.said("think lua(" + mod + ",first,grep," + box + ",*,needle)"));
    assertEquals("12a|b c00", god.said("think lua(" + mod + ",own)"));
  }

  @Test
  void listsAreNotCutWhereTheTextIs() throws IOException {
    String mod =
        module(
            god,
            "Many",
            "local M = {}",
            "function M.fill()",
            "  for i = 1, 400 do mush.set(mush.executor, 'A_RATHER_LONG_NAME_' .. i, 'x') end",
            "end",
            "function M.count()",
            "  local spec = mush.executor .. '/A_RATHER*'",
            "  local list = mush.fn.lattr(spec)",
            "  local words = select(2, mush.text.lattr(spec):gsub('%S+', ''))",
            "  return #list .. ' ' .. list[400] .. ' ' .. tostring(words < 400)",
            "end",
            "return M");
    god.command("think lua(" + mod + ",fill)");
    assertEquals("400 A_RATHER_LONG_NAME_400 true", god.said("think lua(" + mod + ",count)"));
  }

  @Test
  void failedListsRaise() throws IOException {
    String mod =
        module(
            alice,
            "Asker",
            "local M = {}",
            "function M.try(name, ...) return select(2, pcall(mush.fn[name], ...)) end",
            "return M");
    String call = "think lua(" + mod + ",try,";
    String denied = "no such object, or permission denied";
    assertTrue(alice.said(call + "children,#1)").endsWith("children: #-1 NO PERMISSION TO USE"));
    assertTrue(alice.said(call + "lcon,#1)").endsWith("lcon: " + denied));
    assertTrue(alice.said(call + "lattr,nowhere)").endsWith("lattr: #-1 NO MATCH"));
    assertTrue(alice.said(call + "ports,me)").endsWith("ports: " + denied));
    assertTrue(alice.said(call + "lparent,#1)").endsWith("PERMISSION DENIED"));
    assertTrue(alice.said(call + "lcon)").contains("EXPECTS 1 ARGUMENTS"));
    god.command("@admin function_access=lwho wizard");
    assertTrue(alice.said(call + "lwho)").endsWith("PERMISSION DENIED"));
  }

  /** {@code mush.fn} gives each result as the type its function declares. */
  @Test
  void resultsHaveTheirOwnTypes() throws IOException {
    String box = thing(god, "Box");
    String mod =
        module(
            god,
            "Types",
            "local M = {}",
            "function M.show(name, ...)",
            "  local ok, v = pcall(mush.fn[name], ...)",
            "  return (ok and type(v) or 'error') .. ' ' .. tostring(v)",
            "end",
            "function M.text(name, ...) local v = mush.text[name](...) return type(v) .. ' ' .. v end",
            "return M");
    String show = "think lua(" + mod + ",show,";
    String[][] cases = {
      {"hasflag,#1,CONNECTED", "boolean true"},
      {"hasflag," + box + ",CONNECTED", "boolean false"},
      {"and,1,0", "boolean false"},
      {"strmatch,abc,a*", "boolean true"},
      {"add,1,2", "number 3"},
      {"fdiv,1,4", "number 0.25"},
      {"round,2.5,2", "number 2.5"},
      {"strlen,", "number 0"},
      {"conn,nobody", "number -1"},
      {"pos,x,abc", "nil nil"},
      {"pos,c,abc", "number 3"},
      {"match,a b,x*", "nil nil"},
      {"member,a b,b", "number 2"},
      {"member,a b,x", "nil nil"},
      {"wordpos,a b,9", "nil nil"},
      {"money,nobody", "nil nil"},
      {"owner," + box, "string #1"},
      {"parent," + box, "nil nil"},
      {"num,nothing here", "nil nil"},
      {"pfind,nobody", "nil nil"},
      {"name," + box, "string Box"},
      {"mid,12345,1,2", "string 23"},
    };
    for (String[] c : cases) {
      assertEquals(c[1], god.said(show + c[0] + ")"), c[0]);
    }
    assertEquals("string 1", god.said("think lua(" + mod + ",text,hasflag,#1,CONNECTED)"));
    assertEquals("string #-1", god.said("think lua(" + mod + ",text,parent," + box + ")"));
    for (String failing :
        List.of("hasflag,nothing here,DARK", "fdiv,1,0", "sqrt,-1", "elock,nobody,me")) {
      String said = god.said(show + failing + ")");
      assertTrue(said.contains("error ") && said.contains("#-1 "), failing + ": " + said);
    }
  }

  @Test
  void argumentsAndResultsBecomeWhatMushcodeWouldWrite() throws IOException {
    String mod =
        module(
            god,
            "Args",
            "local M = {}",
            "function M.big() return mush.fn.cat(1e15, 2^53, -1e20, 1e-9, 0.5, 7) end",
            "function M.same() return mush.fn.cat(1/3) == tostring(1/3) end",
            "function M.odd() return mush.fn.cat(1/0, -1/0) end",
            "function M.bool() return mush.fn.cat(true, false) end",
            "function M.join() return mush.fn.setunion({'c', 'a'}, {'b', 1}) end",
            "function M.back() return {'#1', '#2', 3} end",
            "function M.none() return {} end",
            "function M.round() return mush.fn.words(mush.fn.lwho()) end",
            "function M.space() return mush.fn.cat({'a b'}) end",
            "function M.empty() return mush.fn.cat({'a', ''}) end",
            "function M.long() local t = {} for i = 1, 2000 do t[i] = '#12345' end",
            "  return mush.fn.words(t) end",
            "return M");
    String call = "think lua(" + mod + ",";
    assertEquals(
        "1000000000000000 9007199254740992 -100000000000000000000 0 0.5 7",
        god.said(call + "big)"));
    assertEquals("1", god.said(call + "same)"));
    assertEquals("Inf -Inf", god.said(call + "odd)"));
    assertEquals("1 0", god.said(call + "bool)"));
    assertEquals("1 a b c", god.said(call + "join)"));
    assertEquals("#1 #2 3", god.said(call + "back)"));
    assertEquals("", god.said(call + "none)"));
    assertEquals("2", god.said(call + "round)"));
    assertTrue(god.said(call + "space)").contains("element 1 is empty or contains a space"));
    assertTrue(god.said(call + "empty)").contains("element 2 is empty or contains a space"));
    assertTrue(god.said(call + "long)").contains("list too long"));
  }

  @Test
  void libraryModulesAreForEveryone() throws IOException {
    // lua_library's object is #3, the first thing made
    assertEquals("#3", thing(god, "Library"));
    String told =
        god.upload("#3/LIB_UTILS", "return { who = function() return mush.executor end }");
    assertTrue(told.contains("Script saved"), told);
    String mod =
        module(
            alice,
            "Mine",
            "return { f = function() return require('lib/utils').who() end,",
            "  g = function() return require('lib/none') end }");
    assertEquals(objectOf(mod), alice.said("think lua(" + mod + ",f)"));
    assertTrue(alice.said("think lua(" + mod + ",g)").contains("not found"));
    assertTrue(alice.said("think lua(#3/LIB_UTILS,who)").contains("no such script"));
  }

  @Test
  void scriptsSurviveADump() throws IOException {
    String mod = module(god, "Box", "return { f = function() return 'kept' end }");
    String text = god.said("think get(" + mod + ")");
    SqliteStore store = new SqliteStore(dir.resolve("dump.db"));
    assertTrue(new Persistence(db, store).dump());
    Database loaded = new Database();
    assertTrue(new Persistence(loaded, store).load());
    MushObject box = loaded.get(Integer.parseInt(objectOf(mod).substring(1)));
    AttributeValue value = box.getAttribute(loaded.attributes().lookup("MOD"));
    assertEquals(text, value.text());
    assertEquals("return { f = function() return 'kept' end }", value.script().source());
  }

  @Test
  void tableFunctionsWork() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "return { f = function()",
            "  local t = {5, 2, 8, 1}",
            "  table.sort(t)",
            "  table.insert(t, 9)",
            "  table.insert(t, 1, 0)",
            "  local gone = table.remove(t, 2)",
            "  return table.concat(t, ' ') .. ' -' .. gone .. ' ' .. select('#', table.unpack(t))",
            "end }");
    assertEquals("0 2 5 8 9 -1 5", god.said("think lua(" + mod + ",f)"));
  }

  @Test
  void valuesGivenToMushcodeAreData() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "local M = {}",
            "function M.add() return mush.fn.add(1, 2, 3) end",
            "function M.echo(x) return mush.fn.cat(x) end",
            "function M.eval(x) return mush.eval(x) end",
            "function M.has() return tostring(mush.fn.s) .. tostring(mush.fn.iter) end",
            "function M.eval1() return mush.fn.eval('[add(1,1)]') end",
            "function M.send(x) mush.command('@pemit %#=got %0', x) end",
            "function M.keeps() n = (n or 0) + 1 return n end",
            "return M");
    assertEquals("6", god.said("think lua(" + mod + ",add)"));
    assertEquals("[add(1,1)]", god.said("think lua(" + mod + ",echo,lit([add(1,1)]))"));
    assertEquals("2", god.said("think lua(" + mod + ",eval,lit([add(1,1)]))"));
    assertEquals("nilnil", god.said("think lua(" + mod + ",has)"));
    String eval1 = god.said("think lua(" + mod + ",eval1)");
    assertTrue(eval1.contains("mush.eval"), eval1);
    String told = god.command("think lua(" + mod + ",send,lit([add(1,1)];think no))") + god.sync();
    assertTrue(told.contains("got [add(1,1)];think no"), told);
    // no state survives a call
    assertEquals("11", god.said("think lua(" + mod + ",keeps)[lua(" + mod + ",keeps)]"));
  }

  @Test
  void theCommandQueuesAndEvalIsForTypingWizards() throws IOException {
    String mod =
        module(
            god,
            "Box",
            "return { tell = function(a, b) mush.fn.pemit('#1', a .. '/' .. b) end,",
            "  show = function() print('printed', 1, true) end }");
    String told = god.command("@lua " + mod + "/tell=one,[add(1,1)]") + god.sync();
    assertTrue(told.contains("one/2"), told);
    told = god.command("@lua " + mod + "/show") + god.sync();
    assertTrue(told.contains("> printed  1  1"), told);
    assertEquals("3  [x]=1", god.said("@lua/eval local x = 1 return x + 2, '[x]=1'"));
    assertTrue(alice.command("@lua/eval return 1").contains("Only a wizard"));
    assertTrue(alice.command("@lua " + mod + "/show").contains("No such script"));
    god.command("@set " + mod + "=visual");
    // readable is enough for lua(), but @lua needs control, like @trigger
    assertTrue(alice.command("@lua " + mod + "/show").contains("Permission denied"));
    told = god.command("@force me=@lua/eval return 1") + god.sync();
    assertTrue(told.contains("Only a wizard"), told);
  }
}
