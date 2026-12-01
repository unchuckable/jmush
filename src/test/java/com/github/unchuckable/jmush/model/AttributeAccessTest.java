package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AttributeAccessTest {

  private Database db;
  private MushObject god;
  private MushObject wizard;
  private MushObject mortal;
  private MushObject other;
  private MushObject thing;
  private AttributeDefinition userAttr;

  private static MushObject player(int dbref) {
    DbRef ref = DbRef.of(dbref);
    return new MushObject().setDbRef(ref).setOwner(ref).setType(ObjectType.PLAYER);
  }

  @BeforeEach
  void setUp() {
    db = new Database();
    god = player(1).addFlag(Flag.WIZARD);
    wizard = player(2).addFlag(Flag.WIZARD);
    mortal = player(3);
    other = player(4);
    thing = new MushObject().setDbRef(DbRef.of(10)).setOwner(mortal.getDbRef());
    db.add(god).add(wizard).add(mortal).add(other).add(thing);
    userAttr = db.attributes().getOrCreate("FOO").orElseThrow();
  }

  private MushObject child(int dbref, MushObject parent) {
    MushObject child =
        new MushObject()
            .setDbRef(DbRef.of(dbref))
            .setOwner(other.getDbRef())
            .setParent(parent.getDbRef());
    db.add(child);
    return child;
  }

  private ReadCheck read(MushObject player, MushObject target, AttributeDefinition attribute) {
    Resolved resolved = AttributeAccess.getInherited(db, target, attribute);
    return AttributeAccess.checkRead(
        Perspective.withoutLocks(db), player, target, attribute, resolved);
  }

  // --- inheritance (atr_pget) ---

  @Test
  void ownValueIsFound() {
    thing.setAttribute(userAttr, "mine");
    assertEquals("mine", AttributeAccess.getInherited(db, thing, userAttr).text());
  }

  @Test
  void parentValueIsInheritedAndTakesTheChildsOwner() {
    thing.setAttribute(userAttr, "from parent");
    MushObject child = child(20, thing);
    Resolved resolved = AttributeAccess.getInherited(db, child, userAttr);
    assertEquals("from parent", resolved.text());
    assertEquals(other.getDbRef(), resolved.owner(), "no explicit owner: the child's owner, as C");
    assertEquals("", AttributeAccess.get(child, userAttr).text(), "atr_get doesn't inherit");
  }

  @Test
  void explicitOwnerIsKept() {
    thing.setAttribute(
        userAttr, AttributeValue.builder().text("x").owner(wizard.getDbRef()).build());
    assertEquals(
        wizard.getDbRef(), AttributeAccess.getInherited(db, child(20, thing), userAttr).owner());
  }

  @Test
  void privateInstanceIsNotInheritedButReadsOnItsOwnObject() {
    thing.setAttribute(
        userAttr, AttributeValue.builder().text("p").flags(Set.of(AttributeFlag.PRIVATE)).build());
    assertEquals("", AttributeAccess.getInherited(db, child(20, thing), userAttr).text());
    assertEquals("p", AttributeAccess.getInherited(db, thing, userAttr).text());
  }

  @Test
  void privateDefinitionStopsTheWalkAfterTheObjectItself() {
    thing.setAttribute(BuiltinAttributes.ALIAS, "alias");
    assertEquals(
        "", AttributeAccess.getInherited(db, child(20, thing), BuiltinAttributes.ALIAS).text());
  }

  @Test
  void walkStopsAfterTenLevels() {
    MushObject top = new MushObject().setDbRef(DbRef.of(100)).setOwner(other.getDbRef());
    db.add(top);
    top.setAttribute(userAttr, "deep");
    MushObject current = top;
    for (int i = 1; i <= 10; i++) {
      current = child(100 + i, current);
      String expected = i <= 9 ? "deep" : "";
      assertEquals(
          expected, AttributeAccess.getInherited(db, current, userAttr).text(), "level " + i);
    }
  }

  @Test
  void garbageParentEndsTheWalk() {
    MushObject garbage = new MushObject().setDbRef(DbRef.of(30)).setType(ObjectType.GARBAGE);
    db.add(garbage);
    garbage.setAttribute(userAttr, "trash");
    assertEquals("", AttributeAccess.getInherited(db, child(31, garbage), userAttr).text());
  }

  @Test
  void storedRecordsOwnerOnlyWhenItDiffersOrFlagsAreSet() {
    // atr_encode: same owner and no flags -> no recorded owner, so an inherited copy takes the
    // reading object's owner; a different owner or any flag -> recorded, so it stays
    assertEquals(null, stored(mortal, Set.of(), mortal).owner());
    assertEquals(wizard.getDbRef(), stored(wizard, Set.of(), mortal).owner());
    assertEquals(mortal.getDbRef(), stored(mortal, Set.of(AttributeFlag.VISUAL), mortal).owner());
  }

  private static AttributeValue stored(
      MushObject setter, Set<AttributeFlag> flags, MushObject objectOwner) {
    return AttributeValue.builder()
        .text("x")
        .flags(flags)
        .setterOwner(setter.getDbRef())
        .objectOwner(objectOwner.getDbRef())
        .build();
  }

  // --- predicates ---

  @Test
  void wizardnessInheritsOnlyThroughInherit() {
    MushObject wizThing = new MushObject().setDbRef(DbRef.of(40)).setOwner(wizard.getDbRef());
    db.add(wizThing);
    assertFalse(AttributeAccess.isWizard(db, wizThing));
    wizThing.addFlag(Flag.INHERIT);
    assertTrue(AttributeAccess.isWizard(db, wizThing));
    assertTrue(AttributeAccess.inherits(db, mortal), "a player owns itself");
    assertTrue(AttributeAccess.isGod(god));
    assertFalse(AttributeAccess.isGod(wizard));
  }

  @Test
  void seeAllComesFromPowerWizardOrRoyalty() {
    assertFalse(AttributeAccess.seeAll(db, mortal));
    assertTrue(AttributeAccess.seeAll(db, wizard));
    assertTrue(AttributeAccess.seeAll(db, other.addFlag(Flag.ROYALTY)));
    assertTrue(AttributeAccess.seeAll(db, player(5).addPower(Power.SEE_ALL)));
  }

  // --- read permissions (See_attr / check_read_perms) ---

  @Test
  void ownerReadsOwnOdarkUserAttribute() {
    thing.setAttribute(userAttr, "x");
    assertEquals(ReadCheck.ALLOWED, read(mortal, thing, userAttr));
  }

  @Test
  void strangerCannotReadOdarkUserAttribute() {
    thing.setAttribute(userAttr, "x");
    assertEquals(ReadCheck.PERMISSION_DENIED, read(other, thing, userAttr));
    assertEquals("#-1 PERMISSION DENIED", ReadCheck.PERMISSION_DENIED.message());
  }

  @Test
  void visualInstanceIsReadableByAnyone() {
    thing.setAttribute(
        userAttr, AttributeValue.builder().text("x").flags(Set.of(AttributeFlag.VISUAL)).build());
    assertEquals(ReadCheck.ALLOWED, read(other, thing, userAttr));
  }

  @Test
  void visualObjectMakesItsOdarkAttributesExaminable() {
    thing.setAttribute(userAttr, "x").addFlag(Flag.VISUAL);
    assertEquals(ReadCheck.ALLOWED, read(other, thing, userAttr));
  }

  @Test
  void remoteDescIsTooFarAwayButOtherPublicAttributesAreFine() {
    // apart: other in one room, the thing in another (both nowhere would be "nearby", as in C)
    MushObject here = new MushObject().setDbRef(DbRef.of(30)).setType(ObjectType.ROOM);
    MushObject there = new MushObject().setDbRef(DbRef.of(31)).setType(ObjectType.ROOM);
    db.add(here).add(there);
    Locations.move(db, other, here.getDbRef());
    Locations.move(db, thing, there.getDbRef());
    thing.setAttribute(BuiltinAttributes.DESC, "d").setAttribute(BuiltinAttributes.SEX, "s");
    assertEquals(ReadCheck.TOO_FAR_AWAY, read(other, thing, BuiltinAttributes.DESC));
    assertEquals("#-1 TOO FAR AWAY TO SEE", ReadCheck.TOO_FAR_AWAY.message());
    assertEquals(ReadCheck.ALLOWED, read(other, thing, BuiltinAttributes.SEX));
    assertEquals(ReadCheck.ALLOWED, read(mortal, thing, BuiltinAttributes.DESC), "owner: explicit");
    Locations.move(db, other, there.getDbRef());
    assertEquals(ReadCheck.ALLOWED, read(other, thing, BuiltinAttributes.DESC), "nearby now");
  }

  @Test
  void wizardsReadOdarkAndMdarkButOwnersCantReadMdark() {
    thing.setAttribute(userAttr, "x").setAttribute(BuiltinAttributes.COMMENT, "wiz note");
    assertEquals(ReadCheck.ALLOWED, read(wizard, thing, userAttr));
    assertEquals(ReadCheck.ALLOWED, read(wizard, thing, BuiltinAttributes.COMMENT));
    assertEquals(ReadCheck.PERMISSION_DENIED, read(mortal, thing, BuiltinAttributes.COMMENT));
  }

  @Test
  void darkInstanceHidesFromOwnerButNotFromWizards() {
    thing.setAttribute(
        userAttr, AttributeValue.builder().text("x").flags(Set.of(AttributeFlag.DARK)).build());
    // still the owner's own value: See_attr_explicit only looks at the definition's darkness
    assertEquals(ReadCheck.ALLOWED, read(mortal, thing, userAttr));
    assertFalse(
        AttributeAccess.seeAttr(
            Perspective.withoutLocks(db),
            other,
            thing,
            userAttr,
            mortal.getDbRef(),
            Set.of(AttributeFlag.DARK)));
    assertTrue(
        AttributeAccess.seeAttr(
            Perspective.withoutLocks(db),
            wizard,
            thing,
            userAttr,
            mortal.getDbRef(),
            Set.of(AttributeFlag.DARK)));
  }

  @Test
  void locksAndInternalAttributesAreHiddenEvenFromGod() {
    thing.setAttribute(BuiltinAttributes.LOCK, "#1").setAttribute(BuiltinAttributes.PASS, "pw");
    assertEquals(ReadCheck.PERMISSION_DENIED, read(god, thing, BuiltinAttributes.LOCK));
    assertEquals(ReadCheck.PERMISSION_DENIED, read(god, thing, BuiltinAttributes.PASS));
  }

  @Test
  void godSeesOdarkAttributesOfOthers() {
    thing.setAttribute(userAttr, "x");
    assertEquals(ReadCheck.ALLOWED, read(god, thing, userAttr));
  }
}
