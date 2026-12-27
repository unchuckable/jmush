package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@code lattr()}'s order of checks: names first, unless checking the access runs softcode. */
class LattrTest {

  private Database db;
  private MushObject viewer;
  private MushObject thing;

  @BeforeEach
  void setUp() {
    db = new Database();
    viewer = TestGames.object(2, "Viewer", ObjectType.PLAYER, 2);
    MushObject zone = TestGames.object(3, "Zone", ObjectType.THING, 1);
    thing = TestGames.object(4, "Thing", ObjectType.THING, 1).setZone(zone.getDbRef());
    // the zone's ControlLock leaves an item on the zone's stack each time it is evaluated
    zone.setAttribute(attribute("SIDE"), "[push(hit)]1")
        .setAttribute(BuiltinAttributes.LCONTROL, "SIDE/1");
    db.add(TestGames.object(1, "God", ObjectType.PLAYER, 1)).add(viewer).add(zone).add(thing);
    thing.setAttribute(attribute("ST.A"), "1");
    thing.setAttribute(attribute("LOG.A"), "1");
    thing.setAttribute(attribute("ST.B"), "1");
    thing.setAttribute(attribute("LOG.B"), "1");
  }

  private AttributeDefinition attribute(String name) {
    return db.attributes().getOrCreate(name).orElseThrow();
  }

  private String eval(MushObject who, String code) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(who).build();
    return TestParsers.PARSER.parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  void listsMatchingNamesInTheObjectsOrder() {
    thing.setOwner(viewer.getDbRef());
    assertEquals("ST.A ST.B", eval(viewer, "lattr(#4/st.*)"));
    assertEquals("ST.A LOG.A ST.B LOG.B", eval(viewer, "lattr(#4)"));
    assertEquals("", eval(viewer, "lattr(#4/x*)"));
  }

  @Test
  void leavesOutMatchingNamesTheExecutorMayNotSee() {
    thing.setOwner(viewer.getDbRef());
    db.attributes().setFlags(attribute("ST.B"), EnumSet.of(AttributeFlag.MDARK));
    assertEquals("ST.A", eval(viewer, "lattr(#4/st.*)"));
  }

  /** C asks See_attr about every attribute before looking at its name. */
  @Test
  void aControlLockIsEvaluatedForNamesThatDoNotMatchToo() {
    thing.addFlag(Flag.CONTROL_OK);
    assertEquals("ST.A ST.B", eval(viewer, "lattr(#4/st.*)"));
    assertEquals("4", eval(db.get(1), "items(#3)"));
  }
}
