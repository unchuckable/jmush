package com.github.unchuckable.jmush.relay;

import java.nio.ByteBuffer;

/**
 * What the relay and the server say to each other once a connection is open (see {@link
 * Handshake}): frames, in both directions -- a type byte, a four-byte length and that many bytes.
 *
 * <p>{@link #DATA} is from or for the client. {@link #CLOSE} (empty) is the last frame of a
 * direction and ends the session: from the server, the relay drops the client; from the relay, the
 * client has gone. A connection that ends without {@code CLOSE} -- a restart, a crash, a network
 * failure -- leaves the session alone: the relay connects again under the same key.
 *
 * <p>Nothing is lost then, because each side counts the bytes of DATA it has received in a session
 * and keeps those it has sent until the other has them. {@link #PING} carries the sender's count;
 * it's sent for every {@link #ACK_BYTES} received, and after {@link #HEARTBEAT_MILLIS} without
 * anything else, as a sign of life. Who hears nothing for {@link #SILENCE_MILLIS} gives the
 * connection up. On the next one both say their counts in the {@link Handshake}, and what's missing
 * is sent again.
 */
public final class Frames {

  public static final byte DATA = 'D';
  public static final byte CLOSE = 'C';
  public static final byte PING = 'P';

  /** The data of a {@link #PING}: a count of bytes. */
  public static final int COUNT_LENGTH = 8;

  public static final int ACK_BYTES = 4096;

  /** The type byte and the length. */
  public static final int HEADER_LENGTH = 5;

  public static final long HEARTBEAT_MILLIS = 10_000;
  public static final long SILENCE_MILLIS = 60_000;

  /** How long connecting and the handshake may take. */
  public static final long HANDSHAKE_MILLIS = 10_000;

  /**
   * The sockets' buffers for output. Left alone they grow to megabytes per slow client, out of
   * reach of the server's {@code output_limit}.
   */
  public static final int SOCKET_BUFFER = 64 * 1024;

  private Frames() {}

  public static ByteBuffer data(byte[] bytes) {
    return ByteBuffer.allocate(HEADER_LENGTH + bytes.length)
        .put(DATA)
        .putInt(bytes.length)
        .put(bytes)
        .flip();
  }

  public static ByteBuffer close() {
    return header(CLOSE, 0);
  }

  public static ByteBuffer ping(long received) {
    return ByteBuffer.allocate(HEADER_LENGTH + COUNT_LENGTH)
        .put(PING)
        .putInt(COUNT_LENGTH)
        .putLong(received)
        .flip();
  }

  /** Whether {@code type} and {@code length} can start a frame. */
  public static boolean valid(byte type, int length) {
    return switch (type) {
      case DATA -> length >= 0;
      case CLOSE -> length == 0;
      case PING -> length == COUNT_LENGTH;
      default -> false;
    };
  }

  static ByteBuffer header(byte type, int length) {
    return ByteBuffer.allocate(HEADER_LENGTH).put(type).putInt(length).flip();
  }
}
