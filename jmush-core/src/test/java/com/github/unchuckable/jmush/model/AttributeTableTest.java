package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AttributeTableTest {

  @Test
  void generatedTableMatchesSpotCheckedCValues() {
    assertEquals(159, BuiltinAttributes.ALL.size());
    assertEquals(6, BuiltinAttributes.DESC.id());
    assertEquals("Desc", BuiltinAttributes.DESC.name());
    assertEquals(Set.of(AttributeFlag.NOPROG), BuiltinAttributes.DESC.flags());
    assertEquals(100, BuiltinAttributes.VA.id());
    assertEquals(125, BuiltinAttributes.VZ.id());
    assertEquals("DefaultLock", BuiltinAttributes.LOCK.name());
    assertTrue(BuiltinAttributes.LOCK.hasFlag(AttributeFlag.IS_LOCK));
    assertEquals(
        Set.of(
            AttributeFlag.DARK, AttributeFlag.NOPROG, AttributeFlag.NOCMD, AttributeFlag.INTERNAL),
        BuiltinAttributes.PASS.flags());
    Set<Integer> ids = new HashSet<>();
    for (AttributeDefinition definition : BuiltinAttributes.ALL) {
      assertTrue(ids.add(definition.id()), "duplicate id " + definition.id());
      assertTrue(definition.id() < AttributeTable.FIRST_USER_ID);
    }
    assertEquals(0x20000, AttributeFlag.CONST.bit());
  }

  @Test
  void variableLettersMapToVaThroughVz() {
    assertSame(BuiltinAttributes.VA, BuiltinAttributes.variable('a'));
    assertSame(BuiltinAttributes.VZ, BuiltinAttributes.variable('Z'));
  }

  @Test
  void lookupIsCaseInsensitiveAndBuiltinsComeFirst() {
    AttributeTable table = new AttributeTable();
    assertSame(BuiltinAttributes.DESC, table.byName("dEsC").orElseThrow());
    assertSame(BuiltinAttributes.DESC, table.getOrCreate("desc").orElseThrow());
    assertTrue(table.byName("NOSUCH").isEmpty());
  }

  @Test
  void getOrCreateMakesUppercaseOdarkUserAttributes() {
    AttributeTable table = new AttributeTable();
    AttributeDefinition foo = table.getOrCreate("foo").orElseThrow();
    assertEquals("FOO", foo.name());
    assertEquals(256, foo.id());
    assertEquals(Set.of(AttributeFlag.ODARK), foo.flags());
    assertSame(foo, table.getOrCreate("FOO").orElseThrow());
    assertEquals(257, table.getOrCreate("bar").orElseThrow().id());
    assertSame(foo, table.byId(256).orElseThrow());
  }

  @Test
  void namesFollowOkAttrName() {
    AttributeTable table = new AttributeTable();
    assertTrue(table.getOrCreate("1ABC").isEmpty());
    assertTrue(table.getOrCreate("A B").isEmpty());
    assertTrue(table.getOrCreate("").isEmpty());
    assertTrue(table.getOrCreate("A-B_C.D'E?F!G@H#I$J^K&L~M=N+O<P>Q(R)S%T/U").isPresent());
  }

  @Test
  void namesAreTruncatedTo31Characters() {
    AttributeTable table = new AttributeTable();
    String longName = "A".repeat(31) + "XYZ";
    AttributeDefinition definition = table.getOrCreate(longName).orElseThrow();
    assertEquals(31, definition.name().length());
    assertSame(definition, table.byName("A".repeat(31) + "QQQ").orElseThrow());
  }

  @Test
  void deleteThenRecreateGivesANewDefinitionTheOldValuesDontBelongTo() {
    AttributeTable table = new AttributeTable();
    AttributeDefinition old = table.getOrCreate("FOO").orElseThrow();
    MushObject thing = new MushObject().setAttribute(old, "kept");
    assertTrue(table.delete("foo"));
    assertTrue(table.byName("FOO").isEmpty());
    AttributeDefinition recreated = table.getOrCreate("FOO").orElseThrow();
    assertNotSame(old, recreated);
    assertEquals(null, thing.getAttribute(recreated));
    assertFalse(table.delete("Desc"));
  }

  @Test
  void renameCarriesStoredValuesAlong() {
    AttributeTable table = new AttributeTable();
    AttributeDefinition foo = table.getOrCreate("FOO").orElseThrow();
    MushObject thing = new MushObject().setAttribute(foo, "v");
    assertTrue(table.rename("foo", "bar"));
    assertSame(foo, table.byName("BAR").orElseThrow());
    assertEquals("BAR", foo.name());
    assertTrue(table.byName("FOO").isEmpty());
    assertEquals("v", thing.getAttribute(table.byName("bar").orElseThrow()).text());
    assertFalse(table.rename("bar", "Desc"), "can't rename onto a taken name");
    assertFalse(table.rename("Desc", "X"), "built-ins can't be renamed");
  }

  /** The mark {@code isCurrent} reads says what looking the name up would, whatever happens. */
  @Test
  void isCurrentIsWhatTheNameLooksUp() {
    Random random = new Random(1);
    String[] names = {"A", "B", "C", "D", "E", "Comsyshook", "Desc"};
    for (int game = 0; game < 300; game++) {
      AttributeTable table = new AttributeTable();
      List<AttributeDefinition> made = new ArrayList<>(BuiltinAttributes.ALL);
      made.addAll(PatchAttributes.ALL);
      for (int step = 0; step < 40; step++) {
        String name = names[random.nextInt(names.length)];
        String other = names[random.nextInt(names.length)];
        switch (random.nextInt(12)) {
          case 0 -> table.addAlias(name, "Desc");
          case 1 -> table.enablePatchAttribute(PatchAttributes.ALL.get(0));
          case 2, 3, 4 -> table.delete(name);
          case 5, 6, 7 -> table.rename(name, other);
          default -> table.getOrCreate(name).ifPresent(made::add);
        }
        for (String asked : names) {
          assertSame(searched(table, asked), table.lookup(asked), asked);
          assertSame(searched(table, asked), table.lookup(asked.toLowerCase(Locale.ROOT)), asked);
        }
        for (AttributeDefinition definition : made) {
          assertEquals(
              table.lookup(definition.name()) == definition,
              table.isCurrent(definition),
              definition.name());
        }
      }
    }
  }

  /** What {@code name} means, from the tables themselves instead of {@code lookup}'s memory. */
  private static AttributeDefinition searched(AttributeTable table, String name) {
    AttributeDefinition builtin = table.builtinOrAlias(name);
    return builtin != null ? builtin : table.userDefined(name);
  }

  @Test
  void onlyChangesToExistingDefinitionsChangeTheVersion() {
    AttributeTable table = new AttributeTable();
    int version = table.version();
    AttributeDefinition foo = table.getOrCreate("FOO").orElseThrow();
    table.getOrCreate("BAR");
    assertEquals(version, table.version());
    table.setFlags(foo, Set.of(AttributeFlag.NOPROG));
    assertNotEquals(version, version = table.version());
    table.rename("FOO", "BAZ");
    assertNotEquals(version, version = table.version());
    table.addAlias("BAZ", "Desc");
    assertNotEquals(version, version = table.version());
    table.delete("BAR");
    assertNotEquals(version, table.version());
  }

  @Test
  void aNameThatWasNotFoundIsFoundOnceItIsDefined() {
    AttributeTable table = new AttributeTable();
    assertNull(table.lookup("foo"));
    AttributeDefinition foo = table.getOrCreate("FOO").orElseThrow();
    assertSame(foo, table.lookup("foo"));
  }

  @Test
  void rememberedNamesAreBoundedAndNeverLong() {
    AttributeTable table = new AttributeTable();
    for (int i = 0; i < AttributeTable.MAX_FOUND + 100; i++) {
      AttributeDefinition made = table.getOrCreate("N" + i).orElseThrow();
      assertSame(made, table.lookup("n" + i));
      assertTrue(table.foundNames() <= AttributeTable.MAX_FOUND);
    }
    int held = table.foundNames();
    assertSame(table.getOrCreate("A".repeat(31)).orElseThrow(), table.lookup("a".repeat(5000)));
    assertEquals(held, table.foundNames());
  }

  @Test
  void anAliasHidesAUserAttributeUntilItIsRenamed() {
    AttributeTable table = new AttributeTable();
    AttributeDefinition foo = table.getOrCreate("FOO").orElseThrow();
    assertTrue(table.isCurrent(foo));
    assertTrue(table.addAlias("FOO", "Desc"));
    assertFalse(table.isCurrent(foo));
    assertTrue(table.rename("FOO", "BAR"));
    assertTrue(table.isCurrent(foo));
    assertTrue(table.delete("BAR"));
    assertFalse(table.isCurrent(foo));
  }

  @Test
  void importedIdsAdvanceTheCounter() {
    AttributeTable table = new AttributeTable();
    table.define("IMPORTED", 500, Set.of(AttributeFlag.VISUAL));
    assertEquals(501, table.getOrCreate("NEXT").orElseThrow().id());
  }

  @Test
  void defineRejectsBuiltinIdsTakenIdsAndTakenNames() {
    AttributeTable table = new AttributeTable();
    assertTrue(table.define("LOW", 255, Set.of()).isEmpty(), "a built-in's id");
    assertTrue(table.define("DESCRIPTION", 300, Set.of()).isPresent(), "valid, unused id: ok");
    assertTrue(table.define("Desc", 301, Set.of()).isEmpty(), "a built-in's name");
    assertTrue(table.define("OTHER", 300, Set.of()).isEmpty(), "id 300 is taken");
    assertTrue(table.addAlias("DSC", "Desc"));
    assertTrue(table.define("DSC", 302, Set.of()).isEmpty(), "an alias");
    AttributeDefinition kept = table.byId(300).orElseThrow();
    assertEquals("DESCRIPTION", kept.name());
    assertSame(kept, table.define("description", 999, Set.of()).orElseThrow(), "existing name");
  }

  @Test
  void objectAttributesKeepCPerObjectOrder() {
    AttributeTable table = new AttributeTable();
    AttributeDefinition a = table.getOrCreate("A").orElseThrow();
    AttributeDefinition b = table.getOrCreate("B").orElseThrow();
    MushObject thing = new MushObject().setAttribute(b, "1").setAttribute(a, "2");
    assertEquals(java.util.List.of(b, a), java.util.List.copyOf(thing.getAttributes().keySet()));
    thing.setAttribute(b, "changed");
    assertEquals(java.util.List.of(b, a), java.util.List.copyOf(thing.getAttributes().keySet()));
    thing.setAttribute(b, "").setAttribute(b, "back");
    assertEquals(java.util.List.of(a, b), java.util.List.copyOf(thing.getAttributes().keySet()));
  }
}
