package com.github.unchuckable.jmush.relay;

import java.nio.ByteBuffer;

/**
 * What the relay and the server say to each other on a session's local connection.
 *
 * <p>The relay opens one connection per client and starts it with a header line, {@code JMUSH1
 * <session key> <client address>\n}; after that come the client's bytes as they are, and an end of
 * stream when the client is gone. The server answers in frames: a type byte, a four-byte length and
 * that many bytes. {@link #DATA} is for the client; {@link #CLOSE} (empty) ends the client's
 * connection. A server that goes away without {@link #CLOSE} -- a restart, a crash -- leaves the
 * client waiting: the relay connects again, with the same key, once there is a server.
 */
public final class Frames {

  public static final String GREETING = "JMUSH1";

  public static final byte DATA = 'D';
  public static final byte CLOSE = 'C';

  /** The type byte and the length. */
  public static final int HEADER_LENGTH = 5;

  private Frames() {}

  public static ByteBuffer data(byte[] bytes) {
    return ByteBuffer.allocate(HEADER_LENGTH + bytes.length)
        .put(DATA)
        .putInt(bytes.length)
        .put(bytes)
        .flip();
  }

  public static ByteBuffer close() {
    return ByteBuffer.allocate(HEADER_LENGTH).put(CLOSE).putInt(0).flip();
  }

  static byte[] greeting(String key, String address) {
    return (GREETING + " " + key + " " + address + "\n")
        .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  }
}
