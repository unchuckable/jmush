package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Perspective;
import org.junit.jupiter.api.Test;

/** Lock evaluation the corpus can't reach: keys too long or deep for C-sized test input. */
class LocksTest {

  private final Database db = new Database();
  private final MushObject god =
      new MushObject().setDbRef(DbRef.of(1)).setName("Wizard").setType(ObjectType.PLAYER);
  private final MushObject thing = new MushObject().setDbRef(DbRef.of(2)).setName("thing");
  private final ExecutionContext ctx;

  LocksTest() {
    db.add(new MushObject().setDbRef(DbRef.of(0)).setName("Room").setType(ObjectType.ROOM));
    db.add(god).add(thing);
    ctx = ExecutionContext.builder().database(db).player(god).build();
  }

  private boolean passes(String storedKey) {
    Boolexp b = Boolexp.parse(Perspective.withoutLocks(db), god, storedKey, true, m -> {});
    return Locks.eval(ctx, god, thing, thing, b);
  }

  @Test
  void longChainsEvaluateWithoutDeepRecursion() {
    assertTrue(passes("!".repeat(7990) + "(#1)"));
    assertFalse(passes("!".repeat(7991) + "(#1)"));
    assertTrue(passes("(#2)|".repeat(2600) + "(#1)"));
    assertFalse(passes("(#1)&".repeat(2600) + "(#2)"));
  }

  @Test
  void aTreePastTheDepthLimitFailsAsAWhole() {
    Boolexp deep = new Boolexp.Const(DbRef.of(1));
    for (int i = 0; i < 3 * Boolexp.MAX_TREE_DEPTH; i++) {
      deep = new Boolexp.Or(new Boolexp.Not(deep), new Boolexp.Const(DbRef.of(2)));
    }
    assertFalse(Locks.eval(ctx, god, thing, thing, deep));
    // even negated: the failure isn't turned into a pass
    assertFalse(Locks.eval(ctx, god, thing, thing, new Boolexp.Not(deep)));
  }
}
