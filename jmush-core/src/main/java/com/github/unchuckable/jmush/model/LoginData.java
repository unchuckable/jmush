package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CNumbers;
import java.util.Arrays;

/**
 * A player's login record, C's {@code LDATA} as {@code encrypt_logindata} keeps it in the internal
 * {@code Logindata} attribute: how many logins succeeded and failed, the last {@value #GOOD}
 * successful and {@value #BAD} failed ones (host and {@code ctime} text, newest first), and the
 * failures since the last success. {@code record_login} updates it, {@code @last} shows it.
 */
public final class LoginData {

  /** {@code NUM_GOOD}: how many successful logins are remembered. */
  public static final int GOOD = 4;

  /** {@code NUM_BAD}: how many failed logins are remembered. */
  public static final int BAD = 3;

  /** One remembered login: where from and when ({@code ""} when unset, C's NULL). */
  public record Entry(String host, String time) {
    static final Entry NONE = new Entry("", "");

    /** Whether both parts are there -- what {@code disp_from_on} and the login report want. */
    public boolean isSet() {
      return !host.isEmpty() && !time.isEmpty();
    }
  }

  private int totalGood;
  private final Entry[] good = new Entry[GOOD];
  private int newBad;
  private int totalBad;
  private final Entry[] bad = new Entry[BAD];

  private LoginData() {
    Arrays.fill(good, Entry.NONE);
    Arrays.fill(bad, Entry.NONE);
  }

  /** {@code decrypt_logindata}: the record {@code text} holds (empty unless it starts with #). */
  public static LoginData decode(String text) {
    LoginData data = new LoginData();
    if (!text.startsWith("#")) {
      return data;
    }
    Fields fields = new Fields(text, 1);
    data.totalGood = fields.nextInt();
    for (int i = 0; i < GOOD; i++) {
      data.good[i] = new Entry(fields.next(), fields.next());
    }
    data.newBad = fields.nextInt();
    data.totalBad = fields.nextInt();
    for (int i = 0; i < BAD; i++) {
      data.bad[i] = new Entry(fields.next(), fields.next());
    }
    return data;
  }

  /** {@code grabto}'s walk over the {@code ;}-separated fields; missing ones read as empty. */
  private static final class Fields {
    private final String text;
    private int pos;

    Fields(String text, int pos) {
      this.text = text;
      this.pos = pos;
    }

    String next() {
      if (pos >= text.length()) {
        return "";
      }
      int end = text.indexOf(';', pos);
      if (end < 0) {
        end = text.length();
      }
      String field = text.substring(pos, end);
      pos = Math.min(end + 1, text.length());
      return field;
    }

    int nextInt() {
      return CNumbers.atoi(next());
    }
  }

  /** {@code encrypt_logindata}. */
  public String encode() {
    StringBuilder out = new StringBuilder().append('#').append(totalGood).append(';');
    for (Entry e : good) {
      out.append(e.host()).append(';').append(e.time()).append(';');
    }
    out.append(newBad).append(';').append(totalBad).append(';');
    for (Entry e : bad) {
      out.append(e.host()).append(';').append(e.time()).append(';');
    }
    return out.toString();
  }

  /** {@code record_login}'s success: remembered first, the failures since then forgotten. */
  public void recordGood(String host, String time) {
    System.arraycopy(good, 0, good, 1, GOOD - 1);
    good[0] = new Entry(host, time);
    totalGood++;
    newBad = 0;
  }

  /** {@code record_login}'s failure: remembered first, and counted. */
  public void recordBad(String host, String time) {
    System.arraycopy(bad, 0, bad, 1, BAD - 1);
    bad[0] = new Entry(host, time);
    totalBad++;
    newBad++;
  }

  public int totalGood() {
    return totalGood;
  }

  public int totalBad() {
    return totalBad;
  }

  /** Failed logins since the last successful one. */
  public int newBad() {
    return newBad;
  }

  /** The {@code i}th most recent successful login (0: the last). */
  public Entry good(int i) {
    return good[i];
  }

  /** The {@code i}th most recent failed login (0: the last). */
  public Entry bad(int i) {
    return bad[i];
  }
}
