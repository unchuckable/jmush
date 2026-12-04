package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.github.unchuckable.jmush.config.ConfigLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code check_zone} over a CONTROL_OK zone cycle: C stops when the depth reaches {@code
 * zone_recursion_limit} exactly, so a limit of 0 or less never stops it; jmush stops at or past it.
 */
class ZoneWalkLimitTest {

  @TempDir Path dir;

  private int lockChecks;

  private boolean controlsThroughCycle(String limit) throws IOException {
    Path conf = dir.resolve("zones.conf");
    Files.writeString(conf, "zone_recursion_limit " + limit + "\n");
    Database db = new Database(ConfigLoader.load(conf));
    MushObject player = new MushObject().setDbRef(DbRef.of(2)).setType(ObjectType.PLAYER);
    player.setOwner(player.getDbRef());
    MushObject a = new MushObject().setDbRef(DbRef.of(3)).setOwner(DbRef.of(1));
    MushObject b = new MushObject().setDbRef(DbRef.of(4)).setOwner(DbRef.of(1));
    for (MushObject zone : new MushObject[] {a, b}) {
      zone.addFlag(Flag.CONTROL_OK).setAttribute(BuiltinAttributes.LCONTROL, "#1");
    }
    a.setZone(b.getDbRef());
    b.setZone(a.getDbRef());
    db.add(player).add(a).add(b);
    lockChecks = 0;
    Perspective pv =
        new Perspective() {
          @Override
          public Database database() {
            return db;
          }

          @Override
          public boolean couldDoit(MushObject who, MushObject thing, AttributeDefinition lock) {
            lockChecks++;
            return false;
          }
        };
    return AttributeAccess.controls(pv, player, a);
  }

  @Test
  void positiveLimitsCheckOneZoneFewerThanTheLimit() throws IOException {
    assertFalse(controlsThroughCycle("3"));
    assertEquals(2, lockChecks, "as C's == test: levels 0 and 1");
  }

  @Test
  void nonPositiveLimitsGrantNoZoneControlInsteadOfSpinning() {
    for (String limit : new String[] {"0", "-1"}) {
      assertTimeoutPreemptively(
          Duration.ofSeconds(5),
          () -> {
            assertFalse(controlsThroughCycle(limit));
            assertEquals(0, lockChecks);
          });
    }
  }
}
