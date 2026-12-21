package com.github.unchuckable.jmush.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class HandshakeTest {

  @Test
  void aCountIsABytePositionOrNewSession() throws IOException {
    assertEquals(0, Handshake.count("0"));
    assertEquals(123456789012L, Handshake.count("123456789012"));
    assertEquals(Handshake.NEW_SESSION, Handshake.count("-1"));
  }

  /** Even behind a good proof, a broken count ends only that connection. */
  @Test
  void anythingElseIsABrokenHandshake() {
    for (String word : new String[] {"", "x", "-2", "1.5", "99999999999999999999"}) {
      assertThrows(IOException.class, () -> Handshake.count(word), word);
    }
  }
}
