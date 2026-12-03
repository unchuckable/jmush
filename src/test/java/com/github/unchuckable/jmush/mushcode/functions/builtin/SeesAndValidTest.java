package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What the corpus can't show: {@code sees()} with {@code see_owned_dark} on (the oracle runs with
 * it off), and {@code valid(name, ...)} on ANSI codes (the oracle's input filter drops ESC).
 */
class SeesAndValidTest {

  private static final MushcodeParser PARSER =
      new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));
  private static final char ESC = 27;

  private Database db;
  private ExecutionContext ctx;
  private MushObject thing;

  private static MushObject object(int dbref, ObjectType type, int owner) {
    return new MushObject()
        .setDbRef(DbRef.of(dbref))
        .setType(type)
        .setOwner(DbRef.of(owner))
        .setName("Object" + dbref);
  }

  @BeforeEach
  void setUp() {
    db = new Database(); // see_owned_dark on, as C's default
    MushObject god = object(1, ObjectType.PLAYER, 1).addFlag(Flag.WIZARD);
    MushObject viewer = object(2, ObjectType.PLAYER, 2);
    MushObject zone = object(3, ObjectType.THING, 1);
    MushObject room = object(5, ObjectType.ROOM, 1);
    thing = object(4, ObjectType.THING, 1).addFlag(Flag.CONTROL_OK);
    thing.setZone(zone.getDbRef()).setLocation(room.getDbRef());
    AttributeDefinition side = db.attributes().getOrCreate("SIDE").orElseThrow();
    // the zone's ControlLock runs softcode: it leaves an item on the zone's stack each time
    zone.setAttribute(side, "[push(hit)]1").setAttribute(BuiltinAttributes.LCONTROL, "SIDE/1");
    db.add(god).add(viewer).add(zone).add(thing).add(room);
    ctx = ExecutionContext.builder().parser(PARSER).database(db).player(god).build();
  }

  private String eval(String code) {
    return PARSER.parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  void seesLeavesMyopicExamOutWhenTheThingIsVisibleAnyway() {
    assertEquals("1-0", eval("[sees(#2,#4)]-[items(#3)]"), "can_see never reaches MyopicExam");
  }

  @Test
  void seesRunsMyopicExamForADarkThing() {
    thing.addFlag(Flag.DARK);
    assertEquals("1-1", eval("[sees(#2,#4)]-[items(#3)]"), "the viewer controls it via the zone");
  }

  @Test
  void validRejectsNamesThatAreOnlyAnsiCodes() {
    String red = ESC + "[31m";
    String normal = ESC + "[0m";
    assertEquals("0", valid(red + normal));
    assertEquals("0", valid(red));
    assertEquals("0", valid(ESC + "[3"), "an unterminated code is stripped to the end");
    assertEquals("1", valid(red + "A" + normal));
    assertEquals("1", valid(red + " " + normal), "the trailing character is the code's m");
    assertEquals("0", valid(" " + red), "a leading space");
  }

  private String valid(String name) {
    return ObjectFunctions.valid(ctx, List.of(Value.of("name"), Value.of(name))).asString();
  }
}
