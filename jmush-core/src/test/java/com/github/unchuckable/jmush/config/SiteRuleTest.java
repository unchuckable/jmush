package com.github.unchuckable.jmush.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code cf_site}'s parsing and {@code site_check}'s first-match rule. */
class SiteRuleTest {

  private static int check(List<SiteRule> rules, String address) throws Exception {
    return SiteRule.check(rules, InetAddress.getByName(address));
  }

  @Test
  void maskAndCidrFormsMatchTheirRange() throws Exception {
    SiteRule mask = SiteRule.parse("10.1.0.0 255.255.0.0", SiteRule.FORBIDDEN);
    SiteRule cidr = SiteRule.parse("10.1.0.0/16", SiteRule.FORBIDDEN);
    assertEquals(mask, cidr);
    assertEquals(SiteRule.FORBIDDEN, check(List.of(cidr), "10.1.200.3"));
    assertEquals(0, check(List.of(cidr), "10.2.0.1"));
    // an address with bits outside the mask never matches, as in C
    assertEquals(0, check(List.of(SiteRule.parse("10.1.2.3/16", 1)), "10.1.2.3"));
    assertEquals(SiteRule.parse("0.0.0.0/0", 1).mask(), 0); // matches everything
  }

  @Test
  void theFirstMatchingRuleDecides() throws Exception {
    List<SiteRule> rules =
        List.of(
            SiteRule.parse("10.1.2.0/24", 0), // permit_site
            SiteRule.parse("10.0.0.0/8", SiteRule.FORBIDDEN));
    assertEquals(0, check(rules, "10.1.2.9"));
    assertEquals(SiteRule.FORBIDDEN, check(rules, "10.9.9.9"));
  }

  @Test
  void ipv6IsOnlyReadWhenItIsMappedIpv4() throws Exception {
    List<SiteRule> rules = List.of(SiteRule.parse("127.0.0.0/8", SiteRule.SUSPECT));
    assertEquals(SiteRule.SUSPECT, check(rules, "::ffff:127.0.0.1"));
    assertEquals(0, check(rules, "::1"));
  }

  @Test
  void addressesAreReadLikeInetAddr() {
    assertEquals(0x0A000008L, SiteRule.inetAddr("10.0.0.010")); // octal
    assertEquals(0x0A0000FFL, SiteRule.inetAddr("10.0.0.0xff"));
    assertEquals(0x0A000102L, SiteRule.inetAddr("10.258")); // the last part fills the rest
    assertNull(SiteRule.inetAddr("10.0.0.256"));
    assertNull(SiteRule.inetAddr("255.255.255.255")); // INADDR_NONE itself
    assertNull(SiteRule.inetAddr("10.0.0.1x"));
  }

  @Test
  void malformedLinesGiveCsComplaints() {
    assertEquals(
        "Missing host address or mask.",
        assertThrows(IllegalArgumentException.class, () -> SiteRule.parse("10.0.0.0", 1))
            .getMessage());
    // sane_inet_addr wants four dotted parts
    assertEquals(
        "Malformed host address: 10.258",
        assertThrows(IllegalArgumentException.class, () -> SiteRule.parse("10.258/8", 1))
            .getMessage());
    assertEquals(
        "Mask bits (33) in CIDR IP prefix out of range.",
        assertThrows(IllegalArgumentException.class, () -> SiteRule.parse("10.0.0.0/33", 1))
            .getMessage());
    assertEquals(
        "Malformed mask address: 255.255.0",
        assertThrows(IllegalArgumentException.class, () -> SiteRule.parse("10.0.0.0 255.255.0", 1))
            .getMessage());
  }

  @Test
  void aFullMaskIsInetAddrsErrorValue() {
    assertEquals(
        "Malformed mask address: 255.255.255.255",
        assertThrows(
                IllegalArgumentException.class, () -> SiteRule.parse("10.0.0.1 255.255.255.255", 1))
            .getMessage());
  }

  @Test
  void configLinesFillTheTwoLists() throws Exception {
    MushConfig config = MushConfig.defaults();
    config.set("forbid_site", "10.0.0.0/8", null);
    config.set("trust_site", "10.1.0.0/16", null);
    config.set("suspect_site", "10.0.0.0/8", null);
    config.set("register_site", "bogus", null);
    assertEquals(1, config.accessSites().size());
    assertEquals(2, config.suspectSites().size());
    assertEquals(
        SiteRule.FORBIDDEN | SiteRule.SUSPECT, config.hostInfo(InetAddress.getByName("10.9.0.1")));
    assertEquals(SiteRule.FORBIDDEN, config.hostInfo(InetAddress.getByName("10.1.0.1")));
  }
}
