package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.DbRef;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ListValueTest {

  @Test
  void equalsAnyValueWithItsText() {
    Value list = ListValue.ofDbRefs(List.of(DbRef.of(1), DbRef.of(22)));
    assertEquals(Value.of("#1 #22"), list);
    assertEquals(list, Value.of("#1 #22"));
    assertEquals(Value.of("#1 #22").hashCode(), list.hashCode());
    assertEquals(Value.of(""), ListValue.ofNames(List.of()));
  }

  @Test
  void dbrefsAreCutAnywhereButKeptWhole() {
    List<DbRef> refs = Collections.nCopies(1500, DbRef.of(12345));
    ListValue list = ListValue.ofDbRefs(refs);
    assertEquals("#12345 ".repeat(1500).substring(0, Lbuf.MAX_LENGTH), list.asString());
    assertEquals(1500, list.items().size());
    assertEquals("#12345", list.items().get(1499));
  }

  @Test
  void namesAreCutBySafeStrsRule() {
    List<String> names = new ArrayList<>(Collections.nCopies(799, "NINE_LONG"));
    names.add("TWELVE_CHARS"); // 7990 characters so far: 9 of room, so it's cut
    names.add("LAST");
    ListValue list = ListValue.ofNames(names);
    assertEquals("NINE_LONG ".repeat(799) + "TWELVE_CH", list.asString());
    assertEquals(names, list.items());

    names.set(0, "ELEVEN_LONG"); // 7 of room: dropped whole, the separators going on
    assertEquals(
        "ELEVEN_LONG " + "NINE_LONG ".repeat(798) + " LAST", ListValue.ofNames(names).asString());
  }
}
