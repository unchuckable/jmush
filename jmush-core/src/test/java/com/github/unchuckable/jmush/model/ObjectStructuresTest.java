package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.github.unchuckable.jmush.model.ObjectStructures.Component;
import com.github.unchuckable.jmush.model.ObjectStructures.Structure;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObjectStructuresTest {

  private static Structure structure(String name, String defaultValue) {
    return new Structure(name, List.of(new Component("c", 'a', defaultValue)), ' ');
  }

  @Test
  void addingAnExistingStructureKeepsTheFirst() {
    ObjectStructures tables = new ObjectStructures();
    Structure first = structure("s", "one");
    tables.addStructure(first);
    tables.addStructure(structure("s", "two"));
    assertSame(first, tables.structure("s"));
    assertEquals("one", tables.component("s.c").defaultValue());
  }

  @Test
  void addingAnExistingInstanceKeepsTheFirst() {
    ObjectStructures tables = new ObjectStructures();
    Structure s = structure("s", "");
    Structure t = structure("t", "");
    tables.addStructure(s);
    tables.addStructure(t);
    tables.addInstance("i", s, List.of("x"));
    tables.addInstance("i", t, List.of("y"));
    assertSame(s, tables.instance("i"));
    assertEquals("x", tables.data("i.c"));
    assertEquals(1, s.instances());
    assertEquals(0, t.instances());
  }

  @Test
  void removingAnUnknownInstanceDoesNothing() {
    ObjectStructures tables = new ObjectStructures();
    tables.removeInstance("nope");
    assertEquals(0, tables.instanceCount());
  }
}
