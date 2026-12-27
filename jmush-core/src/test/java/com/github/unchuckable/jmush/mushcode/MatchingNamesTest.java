package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link MatchingNames}: what {@code lattr()} remembers never outlives what it was read from. */
class MatchingNamesTest {

  private Database db;
  private MushObject owner;
  private MushObject thing;

  @BeforeEach
  void setUp() {
    db = new Database();
    owner = TestGames.object(2, "Owner", ObjectType.PLAYER, 2);
    thing = TestGames.object(3, "Data", ObjectType.THING, 2);
    db.add(TestGames.object(1, "God", ObjectType.PLAYER, 1)).add(owner).add(thing);
    for (int i = 0; i < MatchingNames.MIN_ATTRIBUTES; i++) {
      thing.setAttribute(attribute("LOG." + i), "1");
    }
    thing.setAttribute(attribute("ST.A"), "1");
    thing.setAttribute(attribute("ST.B"), "1");
  }

  private AttributeDefinition attribute(String name) {
    return db.attributes().getOrCreate(name).orElseThrow();
  }

  private String stats() {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(owner).build();
    return TestParsers.PARSER.parse("lattr(#3/st.*)").evaluateExpression(ctx).asString();
  }

  @Test
  void remembersUntilAnAttributeIsAddedOrRemoved() {
    assertEquals("ST.A ST.B", stats());
    Object names = thing.nameCache();
    assertNotNull(names);
    thing.setAttribute(attribute("ST.A"), "another value");
    assertEquals("ST.A ST.B", stats());
    assertSame(names, thing.nameCache());

    thing.setAttribute(attribute("ST.C"), "1");
    assertEquals("ST.A ST.B ST.C", stats());
    thing.clearAttribute(attribute("ST.A"));
    assertEquals("ST.B ST.C", stats());
    thing.setAttribute(attribute("ST.B"), ""); // an empty value clears, too
    assertEquals("ST.C", stats());
  }

  @Test
  void seesRenamedAndDeletedNames() {
    assertEquals("ST.A ST.B", stats());
    db.attributes().rename("ST.A", "OLD.A");
    assertEquals("ST.B", stats());
    db.attributes().rename("LOG.3", "ST.LOG");
    assertEquals("ST.LOG ST.B", stats());
    db.attributes().delete("ST.B");
    assertEquals("ST.LOG", stats());
  }

  @Test
  void asksForAccessEveryTime() {
    assertEquals("ST.A ST.B", stats());
    db.attributes().setFlags(attribute("ST.A"), EnumSet.of(AttributeFlag.MDARK));
    assertEquals("ST.B", stats());
    thing.setOwner(db.get(1).getDbRef());
    thing.setAttribute(attribute("ST.B"), "1");
    db.attributes().setFlags(attribute("ST.B"), EnumSet.of(AttributeFlag.ODARK));
    assertEquals("", stats());
  }

  @Test
  void manyPatternsStartOver() {
    for (int i = 0; i < 3 * MatchingNames.MAX_PATTERNS; i++) {
      assertEquals(1, MatchingNames.of(db, thing, "ST.A" + "*".repeat(i + 1)).size());
    }
    assertEquals("ST.A ST.B", stats());
  }

  @Test
  void smallObjectsKeepNothing() {
    MushObject small = TestGames.object(4, "Small", ObjectType.THING, 2);
    small.setAttribute(attribute("ST.A"), "1");
    assertEquals(1, MatchingNames.of(db, small, "ST.*").size());
    assertNull(small.nameCache());
  }
}
