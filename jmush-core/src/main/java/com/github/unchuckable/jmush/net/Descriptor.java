package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.relay.Frames;
import java.io.ByteArrayOutputStream;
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

  /** The socket -- the client's, or the relay's for it; null while the relay isn't connected. */
  SocketChannel channel;

  /** The relay's key for this session, or null for a client connected directly. */
  final String session;

  /** When the relay was last heard, last written to, and lost ({@code GameServer.millis}). */
  long lastHeard;

  long lastSent;
  long awaySince;

  /** The relay says the client has gone: nothing more comes after the waiting input. */
  boolean gone;

  // the relay's frames: the client's bytes, and the relay's counts
  private final Frames.Reader frames =
      new Frames.Reader() {
        @Override
        protected void data(ByteBuffer part) {
          byte[] bytes = new byte[part.remaining()];
          part.get(bytes);
          received += bytes.length;
          receive(bytes, bytes.length);
          dataReceived = true;
        }

        @Override
        protected void ping(long count) {
          relayReceived = count;
          forgetSent();
        }
      };
  private boolean dataReceived;

  /** Bytes of the client's the relay has passed on in this session, and how many it was told. */
  long received;

  private long receivedTold;

  // output the relay may not have: the blocks sent or begun, oldest first, after the first
  // sentAcked bytes of the session; and the relay's count
  private final Deque<ByteBuffer> sent = new ArrayDeque<>();
  long sentAcked;
  private long relayReceived;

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

  /** What takes this connection's lines raw instead of as commands, or null. */
  Connections.LineCapture capture;

  /** {@code DS_PUEBLOCLIENT}: the client said PUEBLOCLIENT, so its player gets the HTML flag. */
  boolean puebloClient;

  // input: the line being typed, and complete lines waiting for process_commands
  private final byte[] raw = new byte[2 * TextRules.MAX_INPUT_LINE];
  private int rawLength;
  // how many of them are printable ASCII: the line C would have, and whether it lost any
  private int printableLength;
  private boolean truncated;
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

  Descriptor(SocketChannel channel, String session, String address, int number, int outputLimit) {
    this.channel = channel;
    this.session = session;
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
    capture = null;
  }

  /** {@code player} logs in on this connection ({@code DS_CONNECTED}). */
  void logIn(MushObject player, long now) {
    this.player = player;
    connectedAt = now;
  }

  /**
   * {@code process_input}: {@code n} bytes read. A newline ends a line; backspace and DEL take back
   * a printable character and are echoed as C does; past {@link TextRules#MAX_INPUT_LINE}
   * characters are lost. Lines are queued with their other bytes (CR and NUL aside), for a {@link
   * #capture}; a command sees only {@link #printable}'s part, so CR, telnet negotiation and 8-bit
   * bytes vanish, as on 3.0, and an empty line is no command.
   */
  void receive(byte[] buffer, int n) {
    int in = n;
    int lost = 0;
    for (int i = 0; i < n; i++) {
      int c = buffer[i] & 0xff;
      if (c == '\n') {
        if (printableLength == 0) {
          in -= 1;
        }
        String line = new String(raw, 0, rawLength, StandardCharsets.ISO_8859_1);
        input.addLast(truncated ? line + (char) 0 : line);
        rawLength = 0;
        printableLength = 0;
        truncated = false;
      } else if (c == '\b' || c == 127) {
        queueRaw(c == 127 ? "\b \b" : " \b");
        in -= 2;
        if (printableLength > 0) {
          while (!isPrintable(raw[--rawLength])) {
            // drop what the line never had
          }
          printableLength--;
        }
      } else if (isPrintable(c)) {
        if (printableLength < TextRules.MAX_INPUT_LINE && rawLength < raw.length) {
          raw[rawLength++] = (byte) c;
          printableLength++;
        } else {
          in--;
          lost++;
          truncated = true;
        }
      } else {
        in--;
        if (printableLength >= TextRules.MAX_INPUT_LINE) {
          lost++;
        }
        if (c != '\r' && c != 0 && rawLength < raw.length) {
          raw[rawLength++] = (byte) c;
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

  private static boolean isPrintable(int c) {
    return c >= ' ' && c <= '~';
  }

  /** The command in a queued line: its printable ASCII characters. */
  static String printable(String line) {
    int i = 0;
    while (i < line.length() && isPrintable(line.charAt(i))) {
      i++;
    }
    if (i == line.length()) {
      return line;
    }
    StringBuilder out = new StringBuilder(line.length()).append(line, 0, i);
    for (; i < line.length(); i++) {
      if (isPrintable(line.charAt(i))) {
        out.append(line.charAt(i));
      }
    }
    return out.toString();
  }

  /**
   * Takes the relay's frames apart: the client's bytes go to {@link #receive}, CLOSE sets {@link
   * #gone}. Whether there was anything from the client.
   */
  boolean receiveFrames(ByteBuffer in) throws IOException {
    dataReceived = false;
    if (!gone && frames.read(in)) {
      gone = true;
    }
    if (received - receivedTold >= Frames.ACK_BYTES) {
      ping();
    }
    return dataReceived;
  }

  /** Forgets what the relay has. */
  private void forgetSent() {
    while (!sent.isEmpty() && sentAcked < relayReceived) {
      ByteBuffer oldest = sent.peekFirst();
      int n = (int) Math.min(relayReceived - sentAcked, oldest.remaining());
      oldest.position(oldest.position() + n);
      sentAcked += n;
      if (!oldest.hasRemaining()) {
        sent.pollFirst();
      }
    }
  }

  /** Puts {@code block}'s data with what's sent. */
  private void keepSent(ByteBuffer block) {
    if (block.get(0) == Frames.DATA) {
      sent.addLast(block.duplicate().position(Frames.HEADER_LENGTH));
    }
  }

  /** The relay's connection is lost, the session isn't: the output waits for it. */
  void detach(long now) {
    channel = null;
    key = null;
    awaySince = now;
    frames.reset();
    ByteBuffer first = output.peekFirst();
    if (first != null && first.get(0) == Frames.DATA && first.position() > Frames.HEADER_LENGTH) {
      // the relay may have its start: the rest must follow, whatever output_limit drops
      output.pollFirst();
      outputSize -= first.remaining();
      keepSent(first);
    } else if (first != null) {
      outputSize += first.position();
      first.rewind();
    }
  }

  private void putFirst(byte[] data) {
    if (data.length > 0) {
      ByteBuffer block = Frames.data(data);
      output.addFirst(block);
      outputSize += block.remaining();
    }
  }

  /** The relay is on {@code channel}. */
  void attach(SocketChannel channel, SelectionKey key, long now) {
    this.channel = channel;
    this.key = key;
    lastHeard = now;
    lastSent = now;
    receivedTold = received;
  }

  /** Before {@link #attach} for a session that was here: sends again what the relay hasn't got. */
  void resume(long relayReceived) {
    this.relayReceived = relayReceived;
    forgetSent();
    putFirst(sentOutput());
    sent.clear();
  }

  /** Takes over what another server had sent and the relay may not have ({@link #sentOutput}). */
  void restoreSent(long acked, byte[] bytes) {
    sentAcked = acked;
    if (bytes.length > 0) {
      sent.addLast(ByteBuffer.wrap(bytes));
    }
  }

  /** Tells the relay how much has arrived; also a sign of life. */
  void ping() {
    ByteBuffer ping = Frames.ping(received);
    output.addLast(ping);
    outputSize += ping.remaining();
    receivedTold = received;
  }

  /** The next complete line, or null; {@code process_commands}' bookkeeping included. */
  String nextLine() {
    String line = input.pollFirst();
    if (line != null) {
      int length = printable(line).length();
      if (length > 0) {
        inputSize -= length + 1;
      }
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
    // a block the relay has the start of stays, however long (after a lost connection it's all that
    // had been on the way), and takes no room from the others
    ByteBuffer begun =
        session != null && !output.isEmpty() && output.peekFirst().position() > 0
            ? output.pollFirst()
            : null;
    int counted = outputSize - (begun == null ? 0 : begun.remaining());
    if (outputLimit - counted - n < 0 && !output.isEmpty()) {
      ByteBuffer dropped = output.pollFirst();
      outputSize -= dropped.remaining();
      outputLost += dropped.remaining();
    }
    if (begun != null) {
      output.addFirst(begun);
    }
    ByteBuffer block = session == null ? ByteBuffer.wrap(bytes) : Frames.data(bytes);
    output.addLast(block);
    outputSize += block.remaining();
    outputTotal += n;
  }

  /**
   * {@code process_output}: writes queued output until the socket would block. False if the
   * connection failed.
   */
  boolean flush() {
    if (channel == null) {
      return true;
    }
    try {
      while (!output.isEmpty()) {
        // everything in one write, as C's blocks: a text and its CRLF sent separately would make
        // the CRLF wait for the client's (delayed) acknowledgment of the text
        long written = channel.write(output.toArray(ByteBuffer[]::new));
        if (written <= 0) {
          return true;
        }
        lastSent = Frames.millis();
        outputSize -= (int) written;
        while (!output.isEmpty() && !output.peekFirst().hasRemaining()) {
          ByteBuffer block = output.pollFirst();
          if (session != null) {
            keepSent(block);
          }
        }
        forgetSent(); // the relay may have confirmed part of a block before its end was written
      }
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Tells the relay to close the client's connection, after all the output; false if that can't be
   * written now.
   */
  boolean sendClose() {
    if (channel == null || !flush() || hasOutput()) {
      return false;
    }
    try {
      return channel.write(Frames.close()) == Frames.HEADER_LENGTH;
    } catch (IOException e) {
      return false;
    }
  }

  /** The queued output as the client would get it, without the relay's frames. */
  byte[] unsentOutput() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (ByteBuffer block : output) {
      if (session != null && block.get(0) != Frames.DATA) {
        continue;
      }
      int from = Math.max(block.position(), session == null ? 0 : Frames.HEADER_LENGTH);
      bytes.write(block.array(), from, block.limit() - from);
    }
    return bytes.toByteArray();
  }

  /** The output that is sent, but that the relay hasn't confirmed. */
  byte[] sentOutput() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (ByteBuffer block : sent) {
      bytes.write(block.array(), block.arrayOffset() + block.position(), block.remaining());
    }
    return bytes.toByteArray();
  }

  /** The waiting lines and the one being typed, for {@link #receive}. */
  byte[] unreadInput() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    if (capture != null) {
      for (String line : capture.replay()) {
        bytes.writeBytes((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
      }
    }
    for (String line : input) {
      bytes.writeBytes((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
    }
    bytes.write(raw, 0, rawLength);
    return bytes.toByteArray();
  }

  /** Drops everything queued ({@code freeqs}). */
  void clearQueues() {
    output.clear();
    outputSize = 0;
    input.clear();
    rawLength = 0;
    printableLength = 0;
    truncated = false;
    capture = null;
  }
}
