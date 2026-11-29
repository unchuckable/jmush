package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MushObjectTest {

  @Test
  void dbRefDefaultsToNothing() {
    assertEquals(DbRef.NOTHING, new MushObject().getDbRef());
  }

  @Test
  void flagAndPowerGettersAreReadOnlyViews() {
    MushObject obj = new MushObject().addFlag(Flag.WIZARD).addPower(Power.values()[0]);
    assertThrows(UnsupportedOperationException.class, () -> obj.getFlags().add(Flag.DARK));
    assertThrows(UnsupportedOperationException.class, () -> obj.getPowers().clear());
    obj.addFlag(Flag.DARK);
    assertTrue(obj.getFlags().contains(Flag.DARK));
  }

  @Test
  void bulkSettersCopyTheirArgument() {
    Set<Flag> flags = EnumSet.of(Flag.WIZARD);
    MushObject obj = new MushObject().setFlags(flags);
    flags.add(Flag.DARK);
    assertEquals(Set.of(Flag.WIZARD), obj.getFlags());
  }
}
