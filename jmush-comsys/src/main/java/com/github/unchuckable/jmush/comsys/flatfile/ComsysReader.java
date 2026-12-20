package com.github.unchuckable.jmush.comsys.flatfile;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.comsys.ComsysSection;
import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.flatfile.api.FlatfileInput;
import com.github.unchuckable.jmush.flatfile.api.ImportContext;
import com.github.unchuckable.jmush.flatfile.api.LockReader;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * C's {@code load_comsys}/{@code read_comsys} with {@code sanitize_comsys}: a TinyMUSH 3.0 {@code
 * comsys.db} (versions 2 and up; version 1, converted from MUX, needs the channel objects and isn't
 * read) into the comsys module's section. As C: a channel owner that isn't a good player becomes
 * God, a player's first alias to a channel makes it a member (later ones' listening values are
 * dropped), members and each player's aliases are newest first, an empty description or title is
 * none, and aliases of objects that don't exist are dropped. Where C would crash or silently keep a
 * leftover (an alias to an unknown channel, a second channel or alias of the same name), this warns
 * and skips it.
 */
final class ComsysReader {

  private static final class ChannelData {
    final String name;
    int owner;
    int flags;
    int charge;
    int chargeCollected;
    int messagesSent;
    String description;
    String joinLock;
    String transmitLock;
    String receiveLock;
    // newest first, as C's who list
    final List<Row> members = new ArrayList<>();
    final Set<Integer> memberSet = new HashSet<>();

    ChannelData(String name) {
      this.name = name;
    }
  }

  private final FlatfileInput in;
  private final ImportContext context;
  private final LockReader locks;
  private final Map<String, ChannelData> channels = new LinkedHashMap<>();

  private ComsysReader(String text, ImportContext context) {
    this.in = new FlatfileInput(text);
    this.context = context;
    this.locks = new LockReader(in, context.names(), this::error);
  }

  /**
   * Reads a whole {@code comsys.db}, whose lock keys define attribute names in the context's, for
   * the context's flatfile.
   *
   * @throws FlatfileException if it isn't a comsys.db C would read, or is damaged
   */
  static Section read(String text, ImportContext context) {
    return new ComsysReader(text, context).read();
  }

  private FlatfileException error(String message) {
    return new FlatfileException("comsys.db line " + in.line() + ": " + message);
  }

  private Section read() {
    String header = in.getstring(false);
    if (!header.startsWith("+V")) {
      throw error("not a comsys.db (no +V version line)");
    }
    int version = CNumbers.atoi(header.substring(2));
    if (version < 2) {
      throw error("version " + version + " (a MUX conversion) isn't supported");
    }
    while (in.peek() != '+') {
      if (in.peek() == FlatfileInput.EOF) {
        throw error("the file ends among the channels");
      }
      channel(version);
    }
    in.getstring(false); // the alias section's version line
    Map<Integer, List<Row>> aliases = new TreeMap<>();
    Set<String> aliasKeys = new HashSet<>();
    while (in.peek() != '*') {
      if (in.peek() == FlatfileInput.EOF) {
        throw error("the file ends among the aliases");
      }
      alias(aliases, aliasKeys);
    }
    String end = in.getstring(false);
    if (!end.equals("*** END OF DUMP ***")) {
      // C logs it and keeps what it read
      context.warn("comsys.db: unexpected last line " + end);
    }
    List<Row> channelRows = new ArrayList<>();
    List<Row> memberRows = new ArrayList<>();
    for (ChannelData c : channels.values()) {
      channelRows.add(
          ComsysSection.CHANNEL.row(
              c.name,
              c.owner,
              c.flags,
              c.charge,
              c.chargeCollected,
              c.messagesSent,
              c.description,
              c.joinLock,
              c.transmitLock,
              c.receiveLock));
      memberRows.addAll(c.members);
    }
    List<Row> aliasRows = new ArrayList<>();
    aliases.values().forEach(aliasRows::addAll);
    return new Section(
        ComsysSection.NAME,
        List.of(
            new TableRows(ComsysSection.CHANNEL, channelRows),
            new TableRows(ComsysSection.MEMBER, memberRows),
            new TableRows(ComsysSection.ALIAS, aliasRows)));
  }

  private void channel(int version) {
    ChannelData c = new ChannelData(in.getstring(true));
    c.owner = in.getref();
    if (!context.isPlayer(c.owner)) {
      c.owner = Database.GOD.number(); // sanitize
    }
    c.flags = in.getref();
    c.charge = in.getref();
    c.chargeCollected = in.getref();
    c.messagesSent = in.getref();
    String description = in.getstring(true);
    c.description = description.isEmpty() ? null : description;
    if (version > 3) {
      in.getstring(true); // TinyMUSH 3.1's channel header, discarded
    }
    c.joinLock = lock(c.name, version);
    c.transmitLock = lock(c.name, version);
    c.receiveLock = lock(c.name, version);
    in.getstring(false); // the <
    if (channels.putIfAbsent(c.name, c) != null) {
      context.warn("comsys.db: a second channel " + c.name + " left out");
    }
  }

  /** One channel lock and what follows it: a newline, and from version 3 on a {@code -} line. */
  private String lock(String channel, int version) {
    Boolexp b = locks.getboolexp1("channel " + channel);
    if (in.getc() != '\n') {
      throw error("channel " + channel + ": a lock without its newline");
    }
    if (version > 2) {
      int c = in.getc();
      if (c == '\n') {
        in.getc(); // the dash on the next line
        in.getc(); // and its newline
      } else if (c == '-') {
        in.getc();
      } else {
        throw error("channel " + channel + ": a lock without its - line");
      }
    }
    return b == null ? null : Boolexp.unparseStored(context.names(), b);
  }

  private void alias(Map<Integer, List<Row>> aliases, Set<String> aliasKeys) {
    int player = in.getref();
    String channelName = in.getstring(true);
    String alias = in.getstring(true);
    String title = in.getstring(true);
    boolean listening = in.getref() != 0;
    in.getstring(false); // the <
    ChannelData c = channels.get(channelName);
    if (!context.good(player)) {
      // sanitize_comsys: channel_clr of what isn't an object
      context.warn("comsys.db: #" + player + " doesn't exist; its alias " + alias + " left out");
      return;
    }
    if (c == null) {
      context.warn(
          "comsys.db: #" + player + "'s alias " + alias + " is for no channel " + channelName);
      return;
    }
    if (!aliasKeys.add(player + "." + alias)) {
      context.warn("comsys.db: #" + player + "'s second alias " + alias + " left out");
      return;
    }
    aliases
        .computeIfAbsent(player, p -> new ArrayList<>())
        .add(
            0, ComsysSection.ALIAS.row(player, alias, channelName, title.isEmpty() ? null : title));
    if (c.memberSet.add(player)) {
      c.members.add(0, ComsysSection.MEMBER.row(c.name, player, listening ? 1 : 0));
    }
  }
}
