package com.github.unchuckable.jmush.mail;

/**
 * One message in a player's mailbox, C's {@code struct mail}: who it's to and from, the number of
 * its text in the message store, the recipient list it was sent to (dbref numbers and {@code
 * *alias}es), when ({@code ctime()} text), its subject and its {@code read} flags -- the {@code
 * M_*} bits and the folder number in bits 8 to 11.
 */
final class MailItem {

  final int to;
  final int from;
  final int number;
  final String tolist;
  final String time;
  final String subject;
  int read;

  MailItem(int to, int from, int number, String tolist, String time, String subject, int read) {
    this.to = to;
    this.from = from;
    this.number = number;
    this.tolist = tolist;
    this.time = time;
    this.subject = subject;
    this.read = read;
  }

  /** {@code Folder(m)}. */
  int folder() {
    return (read & ~Mail.M_FMASK) >> 8;
  }

  boolean isRead() {
    return (read & Mail.M_ISREAD) != 0;
  }

  boolean has(int flag) {
    return (read & flag) != 0;
  }
}
