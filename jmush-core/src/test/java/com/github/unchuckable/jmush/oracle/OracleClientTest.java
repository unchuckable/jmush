package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;

/** The harness's own safety checks, against a dummy local socket -- no oracle needed. */
class OracleClientTest {

  @Test
  void refusesLineBreaksThatWouldRunASecondCommand() throws IOException {
    try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        OracleClient client = new OracleClient("127.0.0.1", server.getLocalPort())) {
      assertThrows(IllegalArgumentException.class, () -> client.command("think a\n@wipe me"));
      assertThrows(IllegalArgumentException.class, () -> client.eval("a\rb"));
    }
  }

  @Test
  void refusesNonLoopbackHostsUnlessAllowed() {
    assumeFalse(
        Boolean.getBoolean("oracle.allowRemote")
            || "true".equalsIgnoreCase(System.getenv("ORACLE_ALLOW_REMOTE")));
    assertDoesNotThrow(() -> OracleClient.requireLoopback("127.0.0.1"));
    assertDoesNotThrow(() -> OracleClient.requireLoopback("::1"));
    // TEST-NET-1: a literal address, so no DNS lookup is needed
    assertThrows(IOException.class, () -> OracleClient.requireLoopback("192.0.2.1"));
  }
}
