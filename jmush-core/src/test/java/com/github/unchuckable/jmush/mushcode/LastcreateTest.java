package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import org.junit.jupiter.api.Test;

/**
 * {@code lastcreate()}'s success path, which the oracle corpus can't reach: no world object there
 * has a {@code NewObjs} (the server writes it when the object creates something).
 */
class LastcreateTest {

  @Test
  void readsNewObjsByType() {
    Database db = new Database();
    MushObject player =
        new MushObject()
            .setName("P")
            .setDbRef(DbRef.of(2))
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2));
    db.add(player);
    player.setAttribute(BuiltinAttributes.NEWOBJS, "10 11 12 13");
    assertEquals("#10", eval(db, player, "lastcreate(me,room)"));
    assertEquals("#11", eval(db, player, "lastcreate(me,E)"));
    assertEquals("#12", eval(db, player, "lastcreate(me,t)"));
    assertEquals("#13", eval(db, player, "lastcreate(me,player)"));
    // fewer than four numbers: the missing ones are #-1 (C reads uninitialized memory)
    player.setAttribute(BuiltinAttributes.NEWOBJS, "10 -1");
    assertEquals("#-1", eval(db, player, "lastcreate(me,e)"));
    assertEquals("#-1", eval(db, player, "lastcreate(me,t)"));
  }

  private static String eval(Database db, MushObject player, String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(player).build();
    return TestParsers.PARSER.parse(code).evaluateExpression(ctx).asString();
  }
}
