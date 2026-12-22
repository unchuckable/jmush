package com.github.unchuckable.jmush.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link Acceptor}: a failure to accept pauses the listener instead of ending the loop. */
class AcceptorTest {

  @Test
  void aFailurePausesTheListenerAndTheWaitingClientGetsInAfterwards() throws IOException {
    try (Selector selector = Selector.open();
        ServerSocketChannel listener = ServerSocketChannel.open()) {
      listener.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
      listener.configureBlocking(false);
      SelectionKey key = listener.register(selector, SelectionKey.OP_ACCEPT);
      boolean[] failing = {true};
      List<IOException> reported = new ArrayList<>();
      Acceptor acceptor =
          new Acceptor(
              () -> {
                if (failing[0]) {
                  throw new IOException("Too many open files");
                }
                return listener.accept();
              },
              key,
              reported::add);
      assertEquals(5000, acceptor.resume(5000));
      try (Socket client =
          new Socket(InetAddress.getLoopbackAddress(), listener.socket().getLocalPort())) {
        selector.select(5000);
        assertNull(acceptor.accept());
        long now = Frames.millis();
        // the client still waits, but the loop isn't woken for it
        selector.selectedKeys().clear();
        assertEquals(0, selector.selectNow());
        assertEquals(1, reported.size());
        assertEquals(Acceptor.PAUSE_MILLIS, acceptor.resume(0, now), 200);
        assertEquals(10, acceptor.resume(10, now));

        // the next failure so soon isn't reported again
        assertEquals(0, acceptor.resume(0, now + Acceptor.PAUSE_MILLIS));
        assertNull(acceptor.accept());
        assertEquals(1, reported.size());

        failing[0] = false;
        assertEquals(0, acceptor.resume(0, Frames.millis() + Acceptor.PAUSE_MILLIS));
        selector.selectedKeys().clear();
        assertEquals(1, selector.select(5000));
        try (SocketChannel accepted = acceptor.accept()) {
          assertNotNull(accepted);
        }
        assertNull(acceptor.accept());
      }
    }
  }
}
