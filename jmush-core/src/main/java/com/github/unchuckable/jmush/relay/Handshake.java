package com.github.unchuckable.jmush.relay;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * How relay and server prove to each other that they know the shared secret, without sending it.
 * Three lines at the start of every connection:
 *
 * <pre>
 * server: JMUSH2 &lt;server nonce&gt;
 * relay:  JMUSH2 &lt;relay nonce&gt; &lt;session key&gt; &lt;client address&gt; &lt;received&gt; &lt;proof&gt;
 * server: JMUSH2 &lt;received&gt; &lt;proof&gt;
 * </pre>
 *
 * <p>A proof is an HMAC-SHA256 under the secret of who gives it, both nonces and everything else in
 * the line, so it is good for this connection only. The counts are the bytes of the session each
 * side has received so far; the server's is {@link #NEW_SESSION} if it doesn't know the session.
 * The relay sends nothing of the client's before it has seen the server's proof. What follows is
 * neither encrypted nor signed.
 */
public final class Handshake {

  public static final String VERSION = "JMUSH2";

  /** The server's count for a session it doesn't know: both sides start at 0. */
  public static final long NEW_SESSION = -1;

  /**
   * A count from a handshake line: a number of bytes, or {@link #NEW_SESSION}. Anything else ends
   * the connection, like any other broken handshake, even after a good proof.
   */
  public static long count(String word) throws IOException {
    try {
      long count = Long.parseLong(word);
      if (count >= NEW_SESSION) {
        return count;
      }
    } catch (NumberFormatException e) {
      // below
    }
    throw new IOException("not a count: " + word);
  }

  /** No line of the handshake is longer. */
  public static final int MAX_LINE = 400;

  /**
   * Reads a handshake line from {@code channel} into {@code line}, a byte at a time so that nothing
   * after it is taken: whether the line is complete (its newline read, not kept). False when no
   * more has arrived yet; call it again with the same {@code line}.
   *
   * @throws EOFException if the connection has ended
   * @throws IOException if the line is longer than {@link #MAX_LINE}, or the read fails
   */
  public static boolean readLine(ReadableByteChannel channel, StringBuilder line)
      throws IOException {
    ByteBuffer one = ByteBuffer.allocate(1);
    while (true) {
      int got = channel.read(one.clear());
      if (got < 0) {
        throw new EOFException("the connection ended");
      }
      if (got == 0) {
        return false;
      }
      char c = (char) (one.get(0) & 0xff);
      if (c == '\n') {
        return true;
      }
      line.append(c);
      if (line.length() > MAX_LINE) {
        throw new IOException("a handshake line too long");
      }
    }
  }

  private static final int MIN_SECRET = 16;
  private static final SecureRandom RANDOM = new SecureRandom();

  private Handshake() {}

  /** The secret in {@code file}, without surrounding white space. */
  public static byte[] readSecret(Path file) throws IOException {
    String secret = Files.readString(file, StandardCharsets.ISO_8859_1).strip();
    if (secret.length() < MIN_SECRET) {
      throw new IOException(
          file + ": the relay's secret must have at least " + MIN_SECRET + " characters");
    }
    return secret.getBytes(StandardCharsets.ISO_8859_1);
  }

  public static String nonce() {
    byte[] bytes = new byte[16];
    RANDOM.nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  public static String relayProof(
      byte[] secret,
      String serverNonce,
      String relayNonce,
      String key,
      String address,
      String received) {
    return proof(secret, "relay", serverNonce, relayNonce, key, address, received);
  }

  public static String serverProof(
      byte[] secret, String serverNonce, String relayNonce, String key, String received) {
    return proof(secret, "server", serverNonce, relayNonce, key, received);
  }

  private static String proof(byte[] secret, String... parts) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      // the parts have no spaces: they are words of a line
      byte[] text = String.join(" ", parts).getBytes(StandardCharsets.ISO_8859_1);
      return HexFormat.of().formatHex(mac.doFinal(text));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e); // every Java has HmacSHA256
    }
  }

  /** Compares two proofs in constant time. */
  public static boolean matches(String expected, String given) {
    return MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.ISO_8859_1),
        given.getBytes(StandardCharsets.ISO_8859_1));
  }
}
