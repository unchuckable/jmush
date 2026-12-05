package com.github.unchuckable.jmush.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Where objects are: typed views of {@link MushObject}'s C location fields, the list walks over
 * them, and moving -- ports of {@code db.h}'s accessors and {@code DOLIST}, {@code predicates.c}'s
 * {@code where_is}/{@code where_room}/{@code nearby}/{@code insert_first}/{@code remove_first} and
 * {@code move.c}'s {@code move_object}.
 *
 * <p>Contents and exits are C's singly linked lists through {@code next}, newest first ({@code
 * insert_first}), so {@code lcon()}/{@code lexits()} order and {@code next()} come out exactly as
 * in C, and a flatfile's fields load as they are.
 */
public final class Locations {

  private Locations() {
    // static helpers, do not instantiate
  }

  /** {@code Home(x)} -- a player's or thing's home (C's {@code link}). */
  public static DbRef home(MushObject x) {
    return x.getLink();
  }

  /** {@code Dropto(x)} -- a room's dropto (C's {@code location}). */
  public static DbRef dropto(MushObject room) {
    return room.getLocation();
  }

  /** An exit's source: the object it leads out of (C's {@code exits} field of an exit). */
  public static DbRef exitSource(MushObject exit) {
    return exit.getExits();
  }

  /** An exit's destination (C's {@code location} field of an exit). */
  public static DbRef exitDestination(MushObject exit) {
    return exit.getLocation();
  }

  /**
   * The objects of a contents or exits list from {@code head}, like C's {@code DOLIST}: it stops at
   * {@code NOTHING} and also at a member whose {@code next} is itself (that member is left out, as
   * in C). Unlike C, a longer cycle in a corrupt database doesn't loop forever: the walk stops
   * after as many steps as there are objects.
   */
  public static List<MushObject> list(Database db, DbRef head) {
    List<MushObject> members = new ArrayList<>();
    int limit = db.size();
    DbRef current = head;
    while (!current.equals(DbRef.NOTHING) && members.size() <= limit) {
      MushObject object = db.get(current);
      if (object == null || object.getNext().equals(current)) {
        break;
      }
      members.add(object);
      current = object.getNext();
    }
    return members;
  }

  /** {@code DOLIST} over {@code Contents(x)}. */
  public static List<MushObject> contents(Database db, MushObject x) {
    return list(db, x.getContents());
  }

  /** {@code DOLIST} over {@code Exits(x)}. */
  public static List<MushObject> exits(Database db, MushObject x) {
    return list(db, x.getExits());
  }

  /**
   * {@code where_is}: the object a player or thing is in ({@code Location}), the source an exit
   * leads out of ({@code Exits}); {@code NOTHING} for rooms and bad objects.
   */
  public static DbRef whereIs(MushObject what) {
    if (!MushObject.isGood(what)) {
      return DbRef.NOTHING;
    }
    return switch (what.getType()) {
      case PLAYER, THING, ZONE -> what.getLocation();
      case EXIT -> what.getExits();
      default -> DbRef.NOTHING;
    };
  }

  /**
   * {@code where_room}: the room {@code what} ultimately is in (itself, if a room), following
   * locations up to {@code notify_recursion_limit} levels; {@code null} if there's none.
   */
  public static MushObject whereRoom(Database db, MushObject what) {
    MushObject current = what;
    for (int count = db.config().notifyRecursionLimit(); count > 0; count--) {
      if (!MushObject.isGood(current)) {
        break;
      }
      if (current.getType() == ObjectType.ROOM) {
        return current;
      }
      if (!current.getType().hasLocation()) {
        break;
      }
      current = db.get(current.getLocation());
    }
    return null;
  }

  /**
   * {@code nearby(player, thing)}: {@code thing} is in {@code player}, or both are in the same
   * place, or {@code thing} is where {@code player} is.
   */
  public static boolean nearby(MushObject player, MushObject thing) {
    if (!MushObject.isGood(player) || !MushObject.isGood(thing)) {
      return false;
    }
    DbRef thingLoc = whereIs(thing);
    if (thingLoc.equals(player.getDbRef())) {
      return true;
    }
    DbRef playerLoc = whereIs(player);
    return thingLoc.equals(playerLoc) || thing.getDbRef().equals(playerLoc);
  }

  /**
   * {@code move_object}'s list surgery: takes {@code thing} out of its location's contents and puts
   * it first in {@code dest}'s ({@link DbRef#HOME} meaning its home). No messages, no triggers --
   * those belong to the commands that move things.
   */
  public static void move(Database db, MushObject thing, DbRef dest) {
    MushObject source = db.get(thing.getLocation());
    if (!thing.getLocation().equals(DbRef.NOTHING) && source != null) {
      source.setContents(removeFirst(db, source.getContents(), thing));
    }
    DbRef target = dest.equals(DbRef.HOME) ? home(thing) : dest;
    MushObject destination = db.get(target);
    if (!target.equals(DbRef.NOTHING) && destination != null) {
      destination.setContents(insertFirst(destination.getContents(), thing));
    } else {
      thing.setNext(DbRef.NOTHING);
    }
    thing.setLocation(target);
  }

  /**
   * Adds {@code exit} first to {@code source}'s exits list and makes it the exit's source -- what
   * {@code @open} does to the lists.
   */
  /**
   * Carries {@code exit} over to {@code source}'s exit list ({@code get}/{@code drop} of an exit):
   * off its old source's list, onto the front of the new one's.
   */
  public static void moveExit(Database db, MushObject exit, MushObject source) {
    MushObject old = db.get(exit.getExits());
    if (old != null) {
      old.setExits(removeFirst(db, old.getExits(), exit));
    }
    addExit(source, exit);
  }

  public static void addExit(MushObject source, MushObject exit) {
    source.setExits(insertFirst(source.getExits(), exit));
    exit.setExits(source.getDbRef());
  }

  /** {@code insert_first}: {@code thing} becomes the head, followed by the old list. */
  static DbRef insertFirst(DbRef head, MushObject thing) {
    thing.setNext(head);
    return thing.getDbRef();
  }

  /** {@code remove_first}: the list from {@code head} without {@code thing} (its new head). */
  public static DbRef removeFirst(Database db, DbRef head, MushObject thing) {
    if (head.equals(thing.getDbRef())) {
      return thing.getNext();
    }
    for (MushObject previous : list(db, head)) {
      if (previous.getNext().equals(thing.getDbRef())) {
        previous.setNext(thing.getNext());
        return head;
      }
    }
    return head;
  }
}
