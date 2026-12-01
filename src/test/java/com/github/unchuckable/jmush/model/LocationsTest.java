package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LocationsTest {

  private Database db;
  private MushObject room;
  private MushObject other;
  private MushObject a;
  private MushObject b;
  private MushObject c;

  private MushObject add(int dbref, ObjectType type) {
    MushObject object = new MushObject().setDbRef(DbRef.of(dbref)).setType(type);
    db.add(object);
    return object;
  }

  @BeforeEach
  void setUp() {
    db = new Database();
    room = add(0, ObjectType.ROOM);
    other = add(1, ObjectType.ROOM);
    a = add(2, ObjectType.THING);
    b = add(3, ObjectType.THING);
    c = add(4, ObjectType.THING);
  }

  private List<MushObject> contents(MushObject x) {
    return Locations.contents(db, x);
  }

  @Test
  void movedObjectsGoFirst() {
    Locations.move(db, a, room.getDbRef());
    Locations.move(db, b, room.getDbRef());
    Locations.move(db, c, room.getDbRef());
    assertEquals(List.of(c, b, a), contents(room));
    assertEquals(room.getDbRef(), a.getLocation());
  }

  @Test
  void movingOutUnlinksFromTheMiddleHeadAndTail() {
    for (MushObject x : List.of(a, b, c)) {
      Locations.move(db, x, room.getDbRef());
    }
    Locations.move(db, b, other.getDbRef());
    assertEquals(List.of(c, a), contents(room));
    Locations.move(db, c, other.getDbRef());
    assertEquals(List.of(a), contents(room));
    Locations.move(db, a, other.getDbRef());
    assertEquals(List.of(), contents(room));
    assertEquals(List.of(a, c, b), contents(other));
  }

  @Test
  void homeAndNothing() {
    a.setLink(other.getDbRef());
    Locations.move(db, a, room.getDbRef());
    Locations.move(db, a, DbRef.HOME);
    assertEquals(other.getDbRef(), a.getLocation());
    Locations.move(db, a, DbRef.NOTHING);
    assertEquals(DbRef.NOTHING, a.getLocation());
    assertEquals(DbRef.NOTHING, a.getNext());
    assertEquals(List.of(), contents(other));
  }

  @Test
  void listStopsAtASelfLinkedMemberAndLeavesItOutLikeDolist() {
    room.setContents(a.getDbRef());
    a.setNext(b.getDbRef());
    b.setNext(b.getDbRef());
    assertEquals(List.of(a), contents(room));
  }

  @Test
  void aLongerCycleEndsInsteadOfLoopingForever() {
    room.setContents(a.getDbRef());
    a.setNext(b.getDbRef());
    b.setNext(a.getDbRef());
    assertTrue(contents(room).size() <= db.size() + 1);
  }

  @Test
  void whereIsWhereRoomAndNearby() {
    Locations.move(db, a, room.getDbRef());
    Locations.move(db, b, a.getDbRef());
    MushObject exit = add(5, ObjectType.EXIT);
    Locations.addExit(other, exit);
    assertEquals(a.getDbRef(), Locations.whereIs(b));
    assertEquals(other.getDbRef(), Locations.whereIs(exit), "an exit is where it leads out of");
    assertEquals(DbRef.NOTHING, Locations.whereIs(room));
    assertSame(room, Locations.whereRoom(db, b));
    assertTrue(Locations.nearby(a, b), "carried");
    assertTrue(Locations.nearby(b, a), "its location");
    Locations.move(db, c, room.getDbRef());
    assertTrue(Locations.nearby(a, c), "same room");
    assertFalse(Locations.nearby(b, c));
    assertEquals(List.of(exit), Locations.exits(db, other));
  }
}
