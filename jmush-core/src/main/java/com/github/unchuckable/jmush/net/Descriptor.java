package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.TextRules;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * One connection: C's {@code DESC}. Lives on the game thread only, like everything the server
 * touches. Input arrives as bytes and leaves as command lines ({@link #receive}, {@code
 * process_input}); output is queued as bytes and written when the socket takes them ({@link
 * #flush}, {@code process_output}).
 */
final class Descriptor {

  final SocketChannel channel;

  /** The channel's key with the server's selector; set when it's registered. */
  SelectionKey key;

  /** {@code d->addr}: the remote address, as text. */
  final String address;

  /** C's descriptor number: what SESSION's Port column shows. */
  final int number;

  /** {@code d->player}: the logged-in player ({@code DS_CONNECTED}), or null. */
  MushObject player;

  long connectedAt;
  long lastTime;
  int quota;
  int retriesLeft;
  int commandCount;
  String doing = "";
  String outputPrefix;
  String outputSuffix;
  boolean closed;

  /** {@code d->timeout}: seconds the player may be idle here. */
  int timeout;

  /** {@code DS_AUTODARK}: the idle check set the player DARK; typing here undoes it. */
  boolean autoDark;

  /** {@code program_data}: the {@code @program} that gets this connection's next line, or null. */
  Connections.Program program;

  /** {@code DS_PUEBLOCLIENT}: the client said PUEBLOCLIENT, so its player gets the HTML flag. */
  boolean puebloClient;

  // input: the line being typed, and complete lines waiting for process_commands
  private final byte[] raw = new byte[TextRules.MAX_INPUT_LINE];
  private int rawLength;
  final Deque<String> input = new ArrayDeque<>();
  int inputSize;
  int inputTotal;
  int inputLost;

  // output: queued blocks, oldest first
  private final Deque<ByteBuffer> output = new ArrayDeque<>();
  int outputSize;
  int outputTotal;
  int outputLost;

  /** {@code output_limit}: the most bytes queued for this connection. */
  private final int outputLimit;

  /** {@code host_info}: the site's {@code H_*} bits ({@code SiteRule}), from the site lists. */
  int hostInfo;

  /** The remote address the site lists are checked against; null in tests. */
  java.net.InetAddress inetAddress;

  Descriptor(SocketChannel channel, String address, int number, int outputLimit) {
    this.channel = channel;
    this.address = address;
    this.number = number;
    this.outputLimit = outputLimit;
  }

  /** {@code DS_CONNECTED}: a player is logged in on this connection. */
  boolean isConnected() {
    return player != null;
  }

  /**
   * Back at the connect screen, not logged in: {@code initializesock}'s setup for a new connection,
   * and what LOGOUT resets.
   */
  void startLogin(long now, int retryLimit, int quotaMax) {
    player = null;
    connectedAt = now;
    lastTime = 0;
    retriesLeft = retryLimit;
    quota = quotaMax;
    commandCount = 0;
    doing = "";
    outputPrefix = null;
    outputSuffix = null;
    inputTotal = inputSize;
    outputTotal = 0;
  }

  /** {@code player} logs in on this connection ({@code DS_CONNECTED}). */
  void logIn(MushObject player, long now) {
    this.player = player;
    connectedAt = now;
  }

  /**
   * {@code process_input}: {@code n} bytes read. A newline ends a line (an empty one is dropped);
   * backspace and DEL take back a character and are echoed as C does; anything else not printable
   * ASCII is dropped (so CR, telnet negotiation and 8-bit bytes vanish, as on 3.0); past {@link
   * TextRules#MAX_INPUT_LINE} characters are lost.
   */
  void receive(byte[] buffer, int n) {
    int in = n;
    int lost = 0;
    for (int i = 0; i < n; i++) {
      int c = buffer[i] & 0xff;
      if (c == '\n') {
        if (rawLength > 0) {
          input.addLast(new String(raw, 0, rawLength, StandardCharsets.ISO_8859_1));
          rawLength = 0;
        } else {
          in -= 1;
        }
      } else if (c == '\b' || c == 127) {
        queueRaw(c == 127 ? "\b \b" : " \b");
        in -= 2;
        if (rawLength > 0) {
          rawLength--;
        }
      } else if (rawLength < TextRules.MAX_INPUT_LINE && c >= ' ' && c <= '~') {
        raw[rawLength++] = (byte) c;
      } else {
        in--;
        if (rawLength >= TextRules.MAX_INPUT_LINE) {
          lost++;
        }
      }
    }
    if (in < 0) {
      in = 0;
    }
    inputTotal += n;
    inputSize += in;
    inputLost += lost;
  }

  /** The next complete line, or null; {@code process_commands}' bookkeeping included. */
  String nextLine() {
    String line = input.pollFirst();
    if (line != null) {
      inputSize -= line.length() + 1;
    }
    return line;
  }

  boolean hasOutput() {
    return !output.isEmpty();
  }

  /** {@code queue_rawstring}: text as bytes, no ANSI handling. */
  void queueRaw(String text) {
    queueWrite(text.getBytes(StandardCharsets.ISO_8859_1));
  }

  /**
   * {@code queue_write}: queues {@code bytes}. If that would pass {@code output_limit} it first
   * tries to write what's queued; if it still doesn't fit, the oldest queued block is dropped
   * (counted as lost) -- C drops one 16k block, jmush the oldest block it holds, which is at most a
   * message.
   */
  void queueWrite(byte[] bytes) {
    int n = bytes.length;
    if (n == 0 || closed) {
      return;
    }
    if (outputSize + n > outputLimit) {
      flush();
    }
    if (outputLimit - outputSize - n < 0 && !output.isEmpty()) {
      ByteBuffer dropped = output.pollFirst();
      outputSize -= dropped.remaining();
      outputLost += dropped.remaining();
    }
    output.addLast(ByteBuffer.wrap(bytes));
    outputSize += n;
    outputTotal += n;
  }

  /**
   * {@code process_output}: writes queued output until the socket would block. False if the
   * connection failed.
   */
  boolean flush() {
    try {
      while (!output.isEmpty()) {
        // everything in one write, as C's blocks: a text and its CRLF sent separately would make
        // the CRLF wait for the client's (delayed) acknowledgment of the text
        long written = channel.write(output.toArray(ByteBuffer[]::new));
        if (written <= 0) {
          return true;
        }
        outputSize -= (int) written;
        while (!output.isEmpty() && !output.peekFirst().hasRemaining()) {
          output.pollFirst();
        }
      }
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /** Drops everything queued ({@code freeqs}). */
  void clearQueues() {
    output.clear();
    outputSize = 0;
    input.clear();
    rawLength = 0;
  }
}
