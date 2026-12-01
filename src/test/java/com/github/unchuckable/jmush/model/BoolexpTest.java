package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Parser details the oracle corpus ({@code world-locks.json}) can't show through functions. */
class BoolexpTest {

  private final Database db = new Database();
  private final MushObject room =
      new MushObject().setDbRef(DbRef.of(0)).setName("Room").setType(ObjectType.ROOM);
  private final MushObject god =
      new MushObject().setDbRef(DbRef.of(1)).setName("Wizard").setType(ObjectType.PLAYER);
  private final MushObject ball = new MushObject().setDbRef(DbRef.of(2)).setName("red ball");
  private final MushObject box = new MushObject().setDbRef(DbRef.of(3)).setName("red box");

  BoolexpTest() {
    db.add(room).add(god).add(ball).add(box);
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, ball, room.getDbRef());
    Locations.move(db, box, room.getDbRef());
  }

  private Boolexp typed(String key, List<String> messages) {
    return Boolexp.parse(Perspective.withoutLocks(db), god, key, false, messages::add);
  }

  @Test
  void typedKeysStoreDbrefsAndReportUnknownNames() {
    List<String> messages = new ArrayList<>();
    assertEquals("(#2)|!(#1)", Boolexp.unparseStored(db, typed("red ball | !me", messages)));
    assertNull(typed("nosuch", messages));
    assertNull(typed("red", messages));
    assertEquals(List.of("I don't see nosuch here.", "I don't know which red you mean!"), messages);
  }

  @Test
  void storedKeysRoundTrip() {
    Boolexp b =
        Boolexp.parse(Perspective.withoutLocks(db), god, "!(#1)&((#2)|Sex:m*)", true, m -> {});
    assertEquals("!(#1)&((#2)|Sex:m*)", Boolexp.unparseStored(db, b));
    assertEquals("!*Wizard&(#2|Sex:m*)", Boolexp.unparseFunction(db, b));
    // stored keys accept dbrefs only
    assertNull(Boolexp.parse(Perspective.withoutLocks(db), god, "me", true, m -> {}));
  }

  @Test
  void malformedKeysDontParse() {
    List<String> ignored = new ArrayList<>();
    assertNull(typed("", ignored));
    assertNull(typed("(me", ignored));
    assertNull(typed("me&", ignored));
    assertNull(typed("@sex:m*", ignored)); // @ wants an object
    // C stops at the end of a complete expression: the rest is ignored
    assertEquals("(#1)", Boolexp.unparseStored(db, typed("me)garbage", ignored)));
  }
}
