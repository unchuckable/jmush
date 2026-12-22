package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What a restarting server leaves for the next one: C's {@code restart.db} ({@code
 * dump_restart_db}, {@code load_restart_db}). The sessions are the relay's, by key, newest first;
 * besides what C saves they carry the input not yet processed and the output not yet sent, which C
 * leaves behind.
 *
 * <p>{@code received}, {@code sentAcked} and {@code sent} are where the session stands with the
 * relay (see {@code relay.Frames}).
 *
 * @param closed the keys of sessions that are over although the relay couldn't be told
 */
public record RestartState(
    long startTime,
    int restarts,
    String doingHeader,
    int recordPlayers,
    List<Session> sessions,
    List<String> closed) {

  private static final int FORMAT = 3;

  /**
   * One connection; {@code player} is -1 if nobody is logged in on it, else the player's dbref and
   * {@code playerName} its name then.
   */
  record Session(
      String key,
      String address,
      int number,
      int player,
      String playerName,
      long connectedAt,
      long lastTime,
      int commandCount,
      int timeout,
      int hostInfo,
      boolean autoDark,
      boolean puebloClient,
      boolean gone,
      String doing,
      String outputPrefix,
      String outputSuffix,
      long received,
      long sentAcked,
      byte[] sent,
      byte[] input,
      byte[] output) {

    /** A session nobody is logged in on, everything else zero, {@code false} or {@code null}. */
    static Builder builder() {
      return new Builder();
    }

    static final class Builder {
      private String key;
      private String address;
      private int number;
      private int player = -1;
      private String playerName;
      private long connectedAt;
      private long lastTime;
      private int commandCount;
      private int timeout;
      private int hostInfo;
      private boolean autoDark;
      private boolean puebloClient;
      private boolean gone;
      private String doing;
      private String outputPrefix;
      private String outputSuffix;
      private long received;
      private long sentAcked;
      private byte[] sent;
      private byte[] input;
      private byte[] output;

      private Builder() {}

      Builder key(String key) {
        this.key = key;
        return this;
      }

      Builder address(String address) {
        this.address = address;
        return this;
      }

      Builder number(int number) {
        this.number = number;
        return this;
      }

      Builder player(int player) {
        this.player = player;
        return this;
      }

      Builder playerName(String playerName) {
        this.playerName = playerName;
        return this;
      }

      Builder connectedAt(long connectedAt) {
        this.connectedAt = connectedAt;
        return this;
      }

      Builder lastTime(long lastTime) {
        this.lastTime = lastTime;
        return this;
      }

      Builder commandCount(int commandCount) {
        this.commandCount = commandCount;
        return this;
      }

      Builder timeout(int timeout) {
        this.timeout = timeout;
        return this;
      }

      Builder hostInfo(int hostInfo) {
        this.hostInfo = hostInfo;
        return this;
      }

      Builder autoDark(boolean autoDark) {
        this.autoDark = autoDark;
        return this;
      }

      Builder puebloClient(boolean puebloClient) {
        this.puebloClient = puebloClient;
        return this;
      }

      Builder gone(boolean gone) {
        this.gone = gone;
        return this;
      }

      Builder doing(String doing) {
        this.doing = doing;
        return this;
      }

      Builder outputPrefix(String outputPrefix) {
        this.outputPrefix = outputPrefix;
        return this;
      }

      Builder outputSuffix(String outputSuffix) {
        this.outputSuffix = outputSuffix;
        return this;
      }

      Builder received(long received) {
        this.received = received;
        return this;
      }

      Builder sentAcked(long sentAcked) {
        this.sentAcked = sentAcked;
        return this;
      }

      Builder sent(byte[] sent) {
        this.sent = sent;
        return this;
      }

      Builder input(byte[] input) {
        this.input = input;
        return this;
      }

      Builder output(byte[] output) {
        this.output = output;
        return this;
      }

      Session build() {
        return new Session(
            key,
            address,
            number,
            player,
            playerName,
            connectedAt,
            lastTime,
            commandCount,
            timeout,
            hostInfo,
            autoDark,
            puebloClient,
            gone,
            doing,
            outputPrefix,
            outputSuffix,
            received,
            sentAcked,
            sent,
            input,
            output);
      }
    }
  }

  /**
   * Marks the players who are still logged in CONNECTED -- right after the database is loaded, so
   * modules loading their state see who is there.
   */
  public void markConnected(Database db) {
    for (Session s : sessions) {
      MushObject player = playerOf(db, s);
      if (player != null) {
        player.addFlag(Flag.CONNECTED);
      }
    }
  }

  /**
   * The session's player in {@code db}: the same dbref, still a player, still of the same name. A
   * server that failed restarts with the last checkpoint, where the dbref may be someone else's (or
   * no one's): then the session isn't logged in.
   */
  static MushObject playerOf(Database db, Session s) {
    MushObject player = db.get(s.player());
    return player != null
            && player.getType() == ObjectType.PLAYER
            && player.getName().equals(s.playerName())
        ? player
        : null;
  }

  public void write(Path file) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    out.writeInt(FORMAT);
    out.writeLong(startTime);
    out.writeInt(restarts);
    text(out, doingHeader);
    out.writeInt(recordPlayers);
    out.writeInt(sessions.size());
    for (Session s : sessions) {
      text(out, s.key);
      text(out, s.address);
      out.writeInt(s.number);
      out.writeInt(s.player);
      text(out, s.playerName);
      out.writeLong(s.connectedAt);
      out.writeLong(s.lastTime);
      out.writeInt(s.commandCount);
      out.writeInt(s.timeout);
      out.writeInt(s.hostInfo);
      out.writeBoolean(s.autoDark);
      out.writeBoolean(s.puebloClient);
      out.writeBoolean(s.gone);
      text(out, s.doing);
      text(out, s.outputPrefix);
      text(out, s.outputSuffix);
      out.writeLong(s.received);
      out.writeLong(s.sentAcked);
      bytes(out, s.sent);
      bytes(out, s.input);
      bytes(out, s.output);
    }
    out.writeInt(closed.size());
    for (String key : closed) {
      text(out, key);
    }
    // what's typed but not processed may be a password; written aside and renamed into place, so
    // the next server finds the whole file or none
    Path next = file.resolveSibling(file.getFileName() + ".new");
    Files.deleteIfExists(next);
    Files.createFile(
        next, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    try (FileChannel channel = FileChannel.open(next, StandardOpenOption.WRITE)) {
      ByteBuffer buffer = ByteBuffer.wrap(bytes.toByteArray());
      while (buffer.hasRemaining()) {
        channel.write(buffer);
      }
      channel.force(true);
    }
    Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  /** Reads and removes {@code file}; empty if there is none: the server isn't restarting. */
  public static Optional<RestartState> take(Path file) throws IOException {
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    byte[] bytes = Files.readAllBytes(file);
    Files.delete(file);
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    int format = in.readInt();
    if (format != FORMAT) {
      throw new IOException(file + ": unknown format " + format);
    }
    long startTime = in.readLong();
    int restarts = in.readInt();
    String doingHeader = text(in);
    int recordPlayers = in.readInt();
    List<Session> sessions = new ArrayList<>();
    for (int n = in.readInt(); n > 0; n--) {
      sessions.add(
          // in the order write() has them
          Session.builder()
              .key(text(in))
              .address(text(in))
              .number(in.readInt())
              .player(in.readInt())
              .playerName(text(in))
              .connectedAt(in.readLong())
              .lastTime(in.readLong())
              .commandCount(in.readInt())
              .timeout(in.readInt())
              .hostInfo(in.readInt())
              .autoDark(in.readBoolean())
              .puebloClient(in.readBoolean())
              .gone(in.readBoolean())
              .doing(text(in))
              .outputPrefix(text(in))
              .outputSuffix(text(in))
              .received(in.readLong())
              .sentAcked(in.readLong())
              .sent(bytes(in))
              .input(bytes(in))
              .output(bytes(in))
              .build());
    }
    List<String> closed = new ArrayList<>();
    for (int n = in.readInt(); n > 0; n--) {
      closed.add(text(in));
    }
    return Optional.of(
        new RestartState(startTime, restarts, doingHeader, recordPlayers, sessions, closed));
  }

  private static void text(DataOutputStream out, String text) throws IOException {
    bytes(out, text == null ? null : text.getBytes(StandardCharsets.UTF_8));
  }

  private static String text(DataInputStream in) throws IOException {
    byte[] bytes = bytes(in);
    return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
  }

  private static void bytes(DataOutputStream out, byte[] bytes) throws IOException {
    out.writeInt(bytes == null ? -1 : bytes.length);
    if (bytes != null) {
      out.write(bytes);
    }
  }

  private static byte[] bytes(DataInputStream in) throws IOException {
    int length = in.readInt();
    return length < 0 ? null : in.readNBytes(length);
  }
}
