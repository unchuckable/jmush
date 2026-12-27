package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One indexed help file ({@code help.c}): its text and the topic index C's {@code mkindx} would
 * write and {@code helpindex_read} would load, built when the file is read -- jmush needs no {@code
 * .indx} files. The file's {@code & topic} lines start topics; a topic's text runs to the next line
 * starting with {@code &}.
 *
 * <p>Both of C's steps are reproduced: {@code mkindx} reads the file in {@code fgets} chunks of 89
 * characters (a chunk starting with {@code &} starts a topic, even the continuation of a long
 * line), skips the spaces and tabs after the {@code &}, squeezes double spaces and keeps at most 30
 * characters; {@code helpindex_read} lowercases the topic and adds it and each shorter prefix not
 * ending in whitespace, the first file position added for a key winning -- so an earlier topic owns
 * the prefixes it shares with later ones, and a topic whose name ends in a space (or was already
 * someone's prefix) is reachable but never listed by a wildcard search.
 *
 * <p>Divergences: C reads the index at startup (and {@code @readcache}) but the {@code .txt} file
 * at every lookup, so editing it in between shows text from stale positions; jmush reads both at
 * once. C lists wildcard matches in hash-table order, jmush alphabetically.
 *
 * <p>Supplements ({@link #with}, jmush-only) are texts in the same format added after the file's: a
 * topic the file has stays the file's, but a new one's full name wins over a prefix of others,
 * which would hide it.
 */
public final class HelpFile {

  /** A file with no topics: what a missing file gives. */
  public static final HelpFile EMPTY = new HelpFile("");

  // help.h's LINE_SIZE: mkindx's fgets buffer
  private static final int INDEX_LINE_SIZE = 90;
  // help.h's TOPIC_NAME_LEN
  private static final int TOPIC_NAME_LEN = 30;
  // help_write's fgets(line, LBUF_SIZE - 1, fp)
  private static final int READ_LINE_SIZE = Lbuf.SIZE - 1;

  private final String text;
  private final Map<String, Integer> positions = new HashMap<>();
  private final List<String> topics = new ArrayList<>();
  // every topic's name, also those only reachable as a prefix of another
  private final Set<String> names = new HashSet<>();
  private String firstTopic;

  private HelpFile(String text) {
    this(text, text.length());
  }

  /** {@code text} up to {@code ownEnd} is the file's, the rest supplements'. */
  private HelpFile(String text, int ownEnd) {
    this.text = text;
    int pos = 0;
    while (pos < text.length()) {
      int end = chunkEnd(pos, INDEX_LINE_SIZE);
      if (text.charAt(pos) == '&') {
        String topic = topicName(pos + 1, end);
        if (pos < ownEnd) {
          add(topic, end);
        } else {
          addSupplement(topic, end);
        }
      }
      pos = end;
    }
    topics.sort(null);
  }

  /** Indexes {@code text}, a help file's contents. */
  public static HelpFile of(String text) {
    return new HelpFile(text);
  }

  /** Indexes a help file's bytes (C reads them as they are: ISO-8859-1). */
  public static HelpFile of(byte[] raw) {
    return new HelpFile(new String(raw, StandardCharsets.ISO_8859_1));
  }

  /** This file with {@code supplements} added, an earlier one's topic winning over a later's. */
  public HelpFile with(List<String> supplements) {
    if (supplements.isEmpty()) {
      return this;
    }
    StringBuilder all = new StringBuilder(text);
    for (String supplement : supplements) {
      if (!all.isEmpty() && all.charAt(all.length() - 1) != '\n') {
        all.append('\n');
      }
      // a nameless topic: what a supplement has before its first one belongs to nobody
      all.append("&\n").append(supplement);
    }
    return new HelpFile(all.toString(), text.length());
  }

  /** Where {@code fgets(buf, size)} starting at {@code from} stops: after a newline or size-1. */
  private int chunkEnd(int from, int size) {
    int limit = Math.min(text.length(), from + size - 1);
    for (int i = from; i < limit; i++) {
      if (text.charAt(i) == '\n') {
        return i + 1;
      }
    }
    return limit;
  }

  /** {@code mkindx}'s topic: leading spaces/tabs skipped, double spaces squeezed, 30 at most. */
  private String topicName(int from, int end) {
    int s = from;
    while (s < end && (text.charAt(s) == ' ' || text.charAt(s) == '\t')) {
      s++;
    }
    StringBuilder topic = new StringBuilder();
    for (; s < end; s++) {
      char c = text.charAt(s);
      if (c == '\n' || c == '\0' || topic.length() >= TOPIC_NAME_LEN) {
        break;
      }
      if (c != ' ' || topic.isEmpty() || topic.charAt(topic.length() - 1) != ' ') {
        topic.append(c);
      }
    }
    return topic.toString();
  }

  /** {@code helpindex_read}: the topic and its prefixes, first position added winning. */
  private void add(String topic, int position) {
    String key = CLocale.toLower(topic);
    name(key);
    for (int n = key.length(); n > 0; n--) {
      if (!CLocale.isSpace(key.charAt(n - 1))
          && positions.putIfAbsent(key.substring(0, n), position) == null
          && n == key.length()) {
        topics.add(key);
      }
    }
  }

  private void addSupplement(String topic, int position) {
    int length = topic.length();
    while (length > 0 && CLocale.isSpace(topic.charAt(length - 1))) {
      length--;
    }
    String key = CLocale.toLower(topic.substring(0, length));
    if (key.isEmpty() || !name(key)) {
      return;
    }
    positions.put(key, position);
    topics.add(key);
    for (int n = length - 1; n > 0; n--) {
      if (!CLocale.isSpace(key.charAt(n - 1))) {
        positions.putIfAbsent(key.substring(0, n), position);
      }
    }
  }

  /** Notes a topic's name: whether it is new. */
  private boolean name(String key) {
    if (firstTopic == null && !key.isEmpty()) {
      firstTopic = key;
    }
    return names.add(key);
  }

  /** The listed topics, alphabetically. */
  public List<String> topics() {
    return Collections.unmodifiableList(topics);
  }

  /** The name of the text's first topic, or {@code null} without any. */
  String firstTopic() {
    return firstTopic;
  }

  /** The text position of the topic {@code key} (lowercase) or a prefix of one, or -1. */
  public int position(String key) {
    Integer position = positions.get(key);
    return position == null ? -1 : position;
  }

  /** The listed topics {@code pattern} matches as a wildcard pattern, alphabetically. */
  public List<String> matching(String pattern) {
    List<String> result = new ArrayList<>();
    for (String topic : topics) {
      if (WildcardMatcher.matches(pattern, topic)) {
        result.add(topic);
      }
    }
    return result;
  }

  /**
   * {@code help_write}'s lines from {@code position}: read in {@code fgets} chunks up to the next
   * one starting with {@code &}, newlines removed.
   */
  public List<String> lines(int position) {
    List<String> lines = new ArrayList<>();
    int pos = position;
    while (pos < text.length() && text.charAt(pos) != '&') {
      int end = chunkEnd(pos, READ_LINE_SIZE);
      int stop = text.charAt(end - 1) == '\n' ? end - 1 : end;
      lines.add(text.substring(pos, stop));
      pos = end;
    }
    return lines;
  }

  /** How many keys the index holds (topics and their prefixes). */
  public int size() {
    return positions.size();
  }
}
