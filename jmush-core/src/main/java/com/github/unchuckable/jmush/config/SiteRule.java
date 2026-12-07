package com.github.unchuckable.jmush.config;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

/**
 * One site rule ({@code SITE}): an IPv4 address and mask with the {@code H_*} bits a matching
 * connection gets. A connection's address matches when {@code (address & mask) == this address} --
 * so, as in C, a rule whose address has bits outside its mask ({@code 10.1.2.3/24}) never matches.
 *
 * <p>A mask of 255.255.255.255 is {@code inet_addr}'s error value, so C refuses it ("Malformed mask
 * address"): a single host must be written {@code <address>/32}.
 *
 * <p>C only knows IPv4. An IPv4-mapped IPv6 address is read as its IPv4 address; any other IPv6
 * address matches no rule (a listed divergence).
 */
public record SiteRule(int address, int mask, int flag) {

  private static final java.util.regex.Pattern SEPARATORS =
      java.util.regex.Pattern.compile("[ \t=,]+");

  /** {@code H_REGISTRATION}: {@code create} is refused, the connect screen is {@code register}. */
  public static final int REGISTRATION = 0x0001;

  /** {@code H_FORBIDDEN}: the connection is refused with the badsite file. */
  public static final int FORBIDDEN = 0x0002;

  /** {@code H_SUSPECT}: wizards hear of its players' connects and disconnects. */
  public static final int SUSPECT = 0x0004;

  /** {@code H_GUEST}: no guests from here. */
  public static final int NO_GUEST = 0x0008;

  /**
   * {@code cf_site}: {@code <address> <mask>} (split on spaces, tabs, {@code =} and {@code ,}) or
   * CIDR {@code <address>/<bits>}; addresses need four dotted parts ({@code sane_inet_addr}), each
   * read by {@code inet_addr}.
   *
   * @throws IllegalArgumentException with C's complaint
   */
  public static SiteRule parse(String value, int flag) {
    int slash = value.indexOf('/');
    int address;
    int mask;
    if (slash < 0) {
      String[] parts =
          Arrays.stream(SEPARATORS.split(value)).filter(p -> !p.isEmpty()).toArray(String[]::new);
      if (parts.length < 2) {
        throw new IllegalArgumentException("Missing host address or mask.");
      }
      address = saneInetAddr(parts[0], "Malformed host address: ");
      mask = saneInetAddr(parts[1], "Malformed mask address: ");
    } else {
      int bits = CNumbers.atoi(value, slash + 1, value.length());
      if (bits > 32 || bits < 0) {
        throw new IllegalArgumentException(
            "Mask bits (" + bits + ") in CIDR IP prefix out of range.");
      }
      mask = bits == 0 ? 0 : 0xFFFFFFFF << (32 - bits);
      address = saneInetAddr(value.substring(0, slash), "Malformed host address: ");
    }
    return new SiteRule(address, mask, flag);
  }

  /** {@code sane_inet_addr}: at least three dots, then {@code inet_addr}. */
  private static int saneInetAddr(String text, String complaint) {
    int dots = 0;
    for (int i = 0; i < text.length(); i++) {
      if (text.charAt(i) == '.') {
        dots++;
      }
    }
    Long parsed = dots < 3 ? null : inetAddr(text);
    if (parsed == null) {
      throw new IllegalArgumentException(complaint + text);
    }
    return (int) (long) parsed;
  }

  /**
   * glibc's {@code inet_addr} ({@code inet_aton}): up to four parts, each decimal, octal ({@code
   * 0}) or hex ({@code 0x}), the last filling the remaining bytes; trailing text after whitespace
   * is ignored. {@code null} where it gives {@code INADDR_NONE} -- including for 255.255.255.255,
   * which is {@code INADDR_NONE} itself.
   */
  static Long inetAddr(String text) {
    long[] parts = new long[4];
    int n = 0;
    int i = 0;
    int len = text.length();
    while (true) {
      if (i >= len || text.charAt(i) < '0' || text.charAt(i) > '9') {
        return null;
      }
      long value = 0;
      int base = 10;
      if (text.charAt(i) == '0') {
        base = 8;
        i++;
        if (i < len && (text.charAt(i) == 'x' || text.charAt(i) == 'X')) {
          base = 16;
          i++;
        }
      }
      while (i < len) {
        char c = text.charAt(i);
        int digit = Character.digit(c, base);
        if (c > 0x7f || digit < 0) {
          break;
        }
        value = value * base + digit;
        if (value > 0xFFFFFFFFL) {
          return null;
        }
        i++;
      }
      if (n == 4) {
        return null;
      }
      parts[n++] = value;
      if (i < len && text.charAt(i) == '.') {
        i++;
        continue;
      }
      break;
    }
    if (i < len && !CLocale.isSpace(text.charAt(i))) {
      return null;
    }
    long result;
    switch (n) {
      case 1 -> result = parts[0];
      case 2 -> {
        if (parts[0] > 0xFF || parts[1] > 0xFFFFFF) {
          return null;
        }
        result = parts[0] << 24 | parts[1];
      }
      case 3 -> {
        if (parts[0] > 0xFF || parts[1] > 0xFF || parts[2] > 0xFFFF) {
          return null;
        }
        result = parts[0] << 24 | parts[1] << 16 | parts[2];
      }
      default -> {
        if (parts[0] > 0xFF || parts[1] > 0xFF || parts[2] > 0xFF || parts[3] > 0xFF) {
          return null;
        }
        result = parts[0] << 24 | parts[1] << 16 | parts[2] << 8 | parts[3];
      }
    }
    return result == 0xFFFFFFFFL ? null : result;
  }

  /** Whether {@code ipv4} (as a big-endian int) is in this rule's range. */
  public boolean matches(int ipv4) {
    return (ipv4 & mask) == address;
  }

  /** {@code site_check}: the flag of the first rule matching {@code address}, else 0. */
  public static int check(List<SiteRule> rules, InetAddress address) {
    Integer ipv4 = ipv4(address);
    if (ipv4 == null) {
      return 0;
    }
    for (SiteRule rule : rules) {
      if (rule.matches(ipv4)) {
        return rule.flag;
      }
    }
    return 0;
  }

  /** The IPv4 address of {@code address} (also IPv4-mapped IPv6), or null. */
  static Integer ipv4(InetAddress address) {
    byte[] b = address.getAddress();
    if (address instanceof Inet4Address) {
      return (b[0] & 0xFF) << 24 | (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | (b[3] & 0xFF);
    }
    if (address instanceof Inet6Address) {
      for (int i = 0; i < 10; i++) {
        if (b[i] != 0) {
          return null;
        }
      }
      if (b[10] == (byte) 0xFF && b[11] == (byte) 0xFF) {
        return (b[12] & 0xFF) << 24 | (b[13] & 0xFF) << 16 | (b[14] & 0xFF) << 8 | (b[15] & 0xFF);
      }
    }
    return null;
  }
}
