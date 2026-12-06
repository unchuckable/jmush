package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.mail.MailSection;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * C's {@code load_mail} and {@code load_malias}: a TinyMUSH 3.0 {@code mail.db} into the mail
 * module's section. Every version C reads: {@code +V5} (what 3.0 writes: quoted strings, the texts
 * after the messages), {@code +V4} (unquoted), {@code +V3}/{@code +V2}/{@code +V1} (each message's
 * text inline, numbered as C numbers them on load; before V3 the recipient list is the recipient,
 * V1 has no subjects) and PennMUSH's {@code +1}. Messages are kept as C keeps them, also those to
 * objects that aren't players (which C's {@code @mail/debug fix} removes; a warning here). C's
 * 8-character {@code fgets} of the end markers, which leaves a stray, unreferenced text 0 behind,
 * isn't reproduced: unreferenced texts aren't saved anyway.
 */
final class MailReader {

  private final FlatfileInput in;
  private final Map<Integer, ObjectRecord> objects;
  private final Consumer<String> warnings;

  private MailReader(String text, Map<Integer, ObjectRecord> objects, Consumer<String> warnings) {
    this.in = new FlatfileInput(text);
    this.objects = objects;
    this.warnings = warnings;
  }

  /**
   * Reads a whole {@code mail.db} for the flatfile's {@code objects} (by dbref number).
   *
   * @throws FlatfileException if it isn't a mail.db C would read
   */
  static Section read(String text, Map<Integer, ObjectRecord> objects, Consumer<String> warnings) {
    return new MailReader(text, objects, warnings).read();
  }

  private FlatfileException error(String message) {
    return new FlatfileException("mail.db line " + in.line() + ": " + message);
  }

  private Section read() {
    String header = in.getstring(false);
    boolean pennsub = false;
    int version;
    if (header.startsWith("+V")
        && header.length() >= 3
        && header.charAt(2) >= '1'
        && header.charAt(2) <= '5') {
      version = header.charAt(2) - '0';
    } else if (header.startsWith("+1")) {
      pennsub = true;
      version = 0;
    } else {
      throw error("not a mail.db (version line " + header + ")");
    }
    boolean subjects = version >= 2;
    boolean tolists = version >= 3;
    boolean newdb = version >= 4;
    boolean quoted = version >= 5;
    if (pennsub) {
      in.getstring(false); // the number of messages
    }
    if (newdb) {
      in.getref(); // mail_db_top
    }
    List<Row> mail = new ArrayList<>();
    Map<Integer, String> texts = new HashMap<>();
    int next = 0; // add_mail_message_nosig's numbering
    while (in.peek() != '*') {
      if (in.peek() == FlatfileInput.EOF) {
        throw error("the file ends among the messages");
      }
      int to = in.getref();
      int from = in.getref();
      int number = newdb ? in.getref() : -1;
      String tolist = tolists ? in.getstring(quoted) : Integer.toString(to);
      String time = in.getstring(quoted);
      String subject = "No subject";
      if (pennsub) {
        subject = in.getstring(quoted);
      }
      if (!newdb) {
        number = next++;
        texts.put(number, in.getstring(quoted));
      }
      if (subjects) {
        subject = in.getstring(quoted);
      }
      int read = in.getref();
      ObjectRecord r = objects.get(to);
      if (r == null || r.type() != ObjectType.PLAYER) {
        warnings.accept("mail.db: mail for #" + to + ", which isn't a player, kept");
      }
      mail.add(MailSection.MAIL.row(to, from, number, tolist, time, subject, read));
    }
    in.getstring(false); // *** END OF DUMP ***
    if (newdb) {
      while (in.peek() != '+') {
        if (in.peek() == FlatfileInput.EOF) {
          throw error("the file ends among the message texts");
        }
        int number = in.getref();
        texts.put(number, in.getstring(quoted));
      }
      in.getstring(false); // +++ END OF DUMP +++
    }
    // C keeps them in recipient order (its hash table, dumped by dbref)
    mail.sort((a, b) -> Integer.compare(a.integer("recipient"), b.integer("recipient")));
    List<Row> messages = new ArrayList<>();
    texts.keySet().stream()
        .sorted()
        .filter(n -> mail.stream().anyMatch(m -> m.integer("number") == n))
        .forEach(n -> messages.add(MailSection.MESSAGE.row(n, texts.get(n))));
    List<Row> aliases = new ArrayList<>();
    List<Row> members = new ArrayList<>();
    readAliases(aliases, members);
    return new Section(
        MailSection.NAME,
        List.of(
            new TableRows(MailSection.MESSAGE, messages),
            new TableRows(MailSection.MAIL, mail),
            new TableRows(MailSection.ALIAS, aliases),
            new TableRows(MailSection.ALIAS_MEMBER, members)));
  }

  /**
   * {@code load_malias}/{@code malias_read}; none if the section is missing, as C logs and goes on.
   */
  private void readAliases(List<Row> aliases, List<Row> members) {
    String begin = in.getstring(false);
    if (!begin.equals("*** Begin MALIAS ***")) {
      if (!begin.isEmpty()) {
        warnings.accept("mail.db: no mail aliases (" + begin + ")");
      }
      return;
    }
    int count = in.getref();
    for (int i = 0; i < count; i++) {
      String counts = in.getstring(false);
      int space = counts.indexOf(' ');
      if (space < 0) {
        throw error("mail alias " + i + ": no owner and member count");
      }
      int owner = CNumbers.atoi(counts, 0, space);
      int numrecep = CNumbers.atoi(counts, space + 1, counts.length());
      String name = in.getstring(false);
      String description = in.getstring(false);
      aliases.add(
          MailSection.ALIAS.row(
              i,
              owner,
              name.length() < 2 ? "" : name.substring(2),
              description.length() < 2 ? "" : description.substring(2)));
      for (int j = 0; j < numrecep; j++) {
        members.add(MailSection.ALIAS_MEMBER.row(i, in.getref()));
      }
    }
  }
}
