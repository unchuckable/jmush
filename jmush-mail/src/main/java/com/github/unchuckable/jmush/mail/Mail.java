package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.model.Database;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeMap;

/**
 * One game's {@code @mail}: what C keeps in {@code mudstate.mail_htab} (each player's mailbox, in
 * arrival order), {@code mudstate.mail_list} (the message texts, shared by every copy of a message
 * and counted) and {@code malias} (the mail aliases, in creation order). On the database as {@code
 * Mail.of(db)}.
 */
public final class Mail {

  // mail.h's message flags
  static final int M_ISREAD = 0x0001;
  static final int M_CLEARED = 0x0002;
  static final int M_URGENT = 0x0004;
  static final int M_MASS = 0x0008;
  static final int M_SAFE = 0x0010;
  static final int M_TAG = 0x0040;
  static final int M_FORWARD = 0x0080;
  static final int M_FMASK = 0xF0FF;
  static final int M_ALL = 0x1000;
  static final int M_MSUNREAD = 0x2000;
  static final int M_REPLY = 0x4000;

  static final int MAX_FOLDERS = 15;

  /** {@code MALIAS_LEN}: an alias holds one member less. */
  static final int MALIAS_LEN = 100;

  /** {@code MA_INC}: how C's alias array grows ({@code @malias/status}'s "Allocated slots"). */
  static final int MA_INC = 2;

  /** What {@code get_mail_message} answers for a message whose text is gone. */
  static final String MISSING_MESSAGE =
      "MAIL: This mail message does not exist in the database. Please alert your admin.";

  /** {@code have_mailer}. */
  final boolean enabled;

  /** {@code mail_expiration}: days before unsafe mail goes at a dump; negative: never. */
  final int expiration;

  // recipient dbref number -> mailbox; C's MAIL_ITER_ALL goes by dbref
  private final TreeMap<Integer, List<MailItem>> boxes = new TreeMap<>();
  // mail_list: message number -> text (null: a free slot) and reference count
  private final List<String> texts = new ArrayList<>();
  private final List<Integer> counts = new ArrayList<>();

  /** {@code malias}, {@code ma_top} entries. */
  final List<MailAlias> aliases = new ArrayList<>();

  /** {@code ma_size}: the alias array's allocated slots. */
  int aliasSlots;

  Mail(boolean enabled, int expiration) {
    this.enabled = enabled;
    this.expiration = expiration;
  }

  /** The game's mail state. */
  public static Mail of(Database db) {
    Mail mail = db.extension(Mail.class);
    if (mail == null) {
      throw new IllegalStateException("the mail module isn't installed");
    }
    return mail;
  }

  /** Forgets everything (before a saved state is loaded). */
  void clear() {
    boxes.clear();
    texts.clear();
    counts.clear();
    aliases.clear();
    aliasSlots = 0;
  }

  // ---------------------------------------------------------------- the message store

  /**
   * {@code add_mail_message}'s storage: {@code text} in the first free slot ({@code
   * make_mail_freelist}), with no references yet.
   */
  int addMessage(String text) {
    int number = texts.indexOf(null);
    if (number < 0) {
      number = texts.size();
      texts.add(null);
      counts.add(0);
    }
    texts.set(number, text);
    counts.set(number, 0);
    return number;
  }

  /**
   * {@code new_mail_message}: a loaded message under its saved number (its references are counted
   * as the mailboxes are loaded).
   */
  void putMessage(int number, String text) {
    while (texts.size() <= number) {
      texts.add(null);
      counts.add(0);
    }
    texts.set(number, text);
  }

  /** {@code add_count}. */
  void addCount(int number) {
    if (number >= 0 && number < counts.size()) {
      counts.set(number, counts.get(number) + 1);
    }
  }

  /** {@code delete_mail_message}: one reference less; the text goes with the last. */
  void deleteMessage(int number) {
    if (number < 0 || number >= texts.size()) {
      return;
    }
    int count = counts.get(number) - 1;
    if (count < 1) {
      texts.set(number, null);
      count = 0;
    }
    counts.set(number, count);
  }

  /**
   * {@code get_mail_message}: the text, or -- if it's gone -- C's complaint (and, as C, one
   * reference less).
   */
  String message(int number) {
    String text = number >= 0 && number < texts.size() ? texts.get(number) : null;
    if (text != null) {
      return text;
    }
    deleteMessage(number);
    return MISSING_MESSAGE;
  }

  /**
   * The numbers of the stored texts still referenced, ascending (C's dump of {@code mail_list}).
   */
  List<Integer> referencedNumbers() {
    List<Integer> out = new ArrayList<>();
    for (int i = 0; i < texts.size(); i++) {
      if (counts.get(i) > 0 && texts.get(i) != null) {
        out.add(i);
      }
    }
    return out;
  }

  /** The text of message {@code number} as stored (null if none). */
  String storedText(int number) {
    return number >= 0 && number < texts.size() ? texts.get(number) : null;
  }

  // ---------------------------------------------------------------- mailboxes

  /** {@code player}'s mailbox, oldest first; empty if none (not to be added to). */
  List<MailItem> box(int player) {
    List<MailItem> box = boxes.get(player);
    return box == null ? List.of() : box;
  }

  /** Appends {@code item} to its recipient's mailbox. */
  void deliver(MailItem item) {
    boxes.computeIfAbsent(item.to, k -> new ArrayList<>()).add(item);
  }

  /** Removes {@code item} from its mailbox and drops its reference to its text. */
  void remove(MailItem item) {
    List<MailItem> box = boxes.get(item.to);
    if (box != null && box.remove(item)) {
      deleteMessage(item.number);
      if (box.isEmpty()) {
        boxes.remove(item.to);
      }
    }
  }

  /** Every message, by recipient dbref and then in mailbox order ({@code MAIL_ITER_ALL}). */
  Iterable<MailItem> all() {
    return () ->
        new Iterator<>() {
          private final Iterator<List<MailItem>> lists = boxes.values().iterator();
          private Iterator<MailItem> current = List.<MailItem>of().iterator();

          @Override
          public boolean hasNext() {
            while (!current.hasNext() && lists.hasNext()) {
              current = lists.next().iterator();
            }
            return current.hasNext();
          }

          @Override
          public MailItem next() {
            if (!hasNext()) {
              throw new NoSuchElementException();
            }
            return current.next();
          }
        };
  }

  /** A copy of every message, for loops that remove some ({@code MAIL_ITER_SAFE}). */
  List<MailItem> allCopy() {
    List<MailItem> out = new ArrayList<>();
    for (MailItem item : all()) {
      out.add(item);
    }
    return out;
  }
}
