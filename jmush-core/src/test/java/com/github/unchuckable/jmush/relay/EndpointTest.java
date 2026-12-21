package com.github.unchuckable.jmush.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class EndpointTest {

  @Test
  void readsHostAndPort() {
    assertEquals(new Endpoint("127.0.0.1", 6271), Endpoint.parse("6271"));
    assertEquals(new Endpoint("game.example", 6271), Endpoint.parse("game.example:6271"));
    assertEquals(new Endpoint("::1", 6271), Endpoint.parse("[::1]:6271"));
    assertEquals("[::1]:6271", Endpoint.parse("[::1]:6271").toString());
  }

  @Test
  void anIpv6AddressNeedsItsBrackets() {
    for (String text : new String[] {"::1", "fe80::1:6271", ":6271", "host:", "host:70000"}) {
      assertThrows(IllegalArgumentException.class, () -> Endpoint.parse(text), text);
    }
  }
}
