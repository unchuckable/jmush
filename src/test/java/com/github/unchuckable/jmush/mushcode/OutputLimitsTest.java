package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Dbref lists past C's 7999-character output buffer -- more objects than an oracle world can
 * reasonably hold. C writes them with {@code safe_chr} and {@code safe_dbref}, so the list is cut
 * wherever the buffer ends, mid-number included.
 */
class OutputLimitsTest {

  private static final MushcodeParser PARSER = TestParsers.PARSER;
  private static final int THINGS = 2000;

  private Database db;
  private MushObject god;

  @BeforeEach
  void setUp() {
    db = new Database();
    MushObject room =
        new MushObject().setDbRef(DbRef.of(0)).setType(ObjectType.ROOM).setOwner(DbRef.of(1));
    god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1))
            .addFlag(Flag.WIZARD);
    db.add(room).add(god);
    Locations.move(db, god, room.getDbRef());
    for (int i = 2; i < 2 + THINGS; i++) {
      MushObject thing =
          new MushObject()
              .setDbRef(DbRef.of(i))
              .setName("thing" + i)
              .setOwner(DbRef.of(1))
              .setParent(DbRef.of(0))
              .setZone(DbRef.of(0));
      db.add(thing);
      Locations.move(db, thing, room.getDbRef());
    }
  }

  private String eval(String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(PARSER).database(db).player(god).build();
    return PARSER.parse(code).evaluateExpression(ctx).asString();
  }

  /** The full list, uncut: what the function would print with an unbounded buffer. */
  private static String full(int from, int to, boolean descending) {
    StringBuilder out = new StringBuilder();
    for (int k = 0; k <= to - from; k++) {
      int n = descending ? to - k : from + k;
      if (out.length() > 0) {
        out.append(' ');
      }
      out.append('#').append(n);
    }
    return out.toString();
  }

  @Test
  void lconIsCutMidDbrefAtTheBufferEnd() {
    String lcon = eval("lcon(#0)");
    assertEquals(7999, lcon.length());
    // newest first: the things #2001 down to #2, then God, who moved in first
    String uncut = full(2, 2001, true) + " #1";
    assertTrue(uncut.length() > 7999);
    assertEquals(uncut.substring(0, 7999), lcon);
  }

  @Test
  void childrenAndZoneListsStopAtTheBufferEndToo() {
    assertEquals(7999, eval("children(#0)").length());
    assertEquals(full(2, 2001, false).substring(0, 7999), eval("children(#0)"));
    assertEquals(7999, eval("xcon(#0,1,3000)").length());
  }

  @Test
  void catStopsAtTheBufferEnd() {
    // C's fun_cat writes through safe_str/safe_chr: thirty full-LBUF arguments still give one LBUF
    String code =
        "strlen(cat(" + String.join(",", Collections.nCopies(30, "repeat(a,7999)")) + "))";
    assertEquals("7999", eval(code));
  }

  @Test
  void structureReadersCreateNoState() {
    eval("[z(inst,comp)][unload(inst)][lstructures()][linstances()]");
    eval("[modify(inst,comp,x)][destruct(inst)][unstructure(struct)]");
    assertNull(god.findTransientState());
  }
}
