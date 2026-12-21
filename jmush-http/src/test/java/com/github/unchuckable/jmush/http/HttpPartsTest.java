package com.github.unchuckable.jmush.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.persist.Section;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The module's pieces without a server: parsing, paths, keys across a restart. */
class HttpPartsTest {

  private static Map<String, String> json(String text) {
    Map<String, String> args = new LinkedHashMap<>();
    Json.fields(text, args);
    return args;
  }

  @Test
  void jsonObjectsBecomeArguments() {
    assertEquals(
        Map.of(
            "a", "x\"y\n" + (char) 0xe9,
            "b", "-1.5e3",
            "c", "1",
            "d", "0",
            "e", "",
            "f", "{\"g\":[1,\"}\"]}"),
        json(
            " {\"A\":\"x\\\"y\\n\\u00e9\", \"b\":-1.5e3,\"c\":true,\"d\":false,\"e\":null,\"f\":{\"g\":[1,\"}\"]}} "));
    assertEquals(Map.of(), json("{}"));
    assertEquals(Map.of("a", "1"), json("{\"a\":1,\"A\":2}"));
    for (String bad :
        List.of("", "[1]", "{\"a\"}", "{\"a\":1", "{\"a\":1} x", "{\"a\":tru}", "{a:1}")) {
      assertThrows(IllegalArgumentException.class, () -> json(bad), bad);
    }
  }

  @Test
  void formsAndHeaders() {
    Map<String, String> args = new LinkedHashMap<>();
    ApiRoute.form("A=1&b=x+y%21&a=2&c&&", args);
    assertEquals(Map.of("a", "1", "b", "x y!", "c", ""), args);
    assertThrows(
        IllegalArgumentException.class, () -> ApiRoute.form("a=%zz", new LinkedHashMap<>()));
    assertEquals("k", ApiRoute.bearer("bearer  k "));
    assertNull(ApiRoute.bearer("Basic k"));
    assertNull(ApiRoute.bearer("Bearer "));
    assertEquals("application/json", ApiRoute.contentType("Application/JSON; charset=utf-8"));
  }

  @Test
  void webhookPaths() {
    assertEquals("/where", HttpApi.path("where"));
    assertEquals("/a/b-c.d_e~f", HttpApi.path(" /a/b-c.d_e~f "));
    for (String bad : List.of("", "/", "a//b", "a/", "a b", "a?b", "%41")) {
      assertNull(HttpApi.path(bad), bad);
    }
  }

  @Test
  void keysSurviveARestartForPlayersStillConnected() {
    Database db = new Database(MushConfig.defaults());
    Players.makeMinimal(db);
    MushObject alice = Players.create(db, "Alice", "secret", false, m -> {});
    MushObject bob = Players.create(db, "Bob", "secret", false, m -> {});
    Game.assemble(db, List.of(new HttpModule()));
    HttpApi api = HttpApi.of(db);
    String aliceKey = api.key(alice.getDbRef());
    api.key(bob.getDbRef());
    assertEquals(aliceKey, api.key(alice.getDbRef())); // the same key again
    HttpSection section = new HttpSection();
    Section saved = new Section("http", section.save(db));
    alice.addFlag(Flag.CONNECTED);
    section.load(db, saved); // a restart: only Alice is still connected
    assertEquals(1, api.keys().size());
    HttpApi.Key key = api.keys().iterator().next();
    assertEquals(alice.getDbRef(), key.player);
    assertEquals(HttpApi.hash(aliceKey), key.hash);
    String fresh = api.key(alice.getDbRef()); // known by its hash only: a new one replaces it
    assertEquals(1, api.keys().size());
    assertEquals(HttpApi.hash(fresh), api.keys().iterator().next().hash);
  }
}
