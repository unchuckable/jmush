package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.flatfile.api.FlatfileOutput;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.PatchAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * {@code db_rw.c}'s {@code db_write}: a jmush database as a TinyMUSH 3.0 flatfile, in the format
 * C's own dumps and {@code dbconvert ... x} write ({@code OUTPUT_VERSION | OUTPUT_FLAGS}: zones,
 * links, parents, three flag words, powers, quoted strings, typed quotas; the lock inline, the name
 * and money in the object record), which C's {@code dbconvert ... i} loads back into a GDBM
 * database. GOING objects (the freelist) are left out, as C leaves them out.
 *
 * <p>Two numbers jmush doesn't keep are written as C starts without them: {@code -R} (the record
 * number of players connected) is 0 and {@code +N} (the next user attribute number) is jmush's own
 * next one.
 */
public final class FlatfileWriter {

  /** {@code OUTPUT_VERSION | OUTPUT_FLAGS}, as the oracle's build writes it. */
  static final int OUTPUT_FLAGS =
      1
          | FlatfileReader.V_ZONE
          | FlatfileReader.V_LINK
          | FlatfileReader.V_PARENT
          | FlatfileReader.V_XFLAGS
          | FlatfileReader.V_POWERS
          | FlatfileReader.V_3FLAGS
          | FlatfileReader.V_QUOTED
          | FlatfileReader.V_TQUOTAS;

  private final Database db;
  private final FlatfileOutput out = new FlatfileOutput();

  private FlatfileWriter(Database db) {
    this.db = db;
  }

  /** The flatfile's text, to be written as ISO-8859-1. */
  public static String write(Database db) {
    FlatfileWriter writer = new FlatfileWriter(db);
    writer.write();
    return writer.out.toString();
  }

  private void write() {
    out.raw("+T" + OUTPUT_FLAGS + "\n+S" + db.top() + "\n+N" + db.attributes().nextId() + "\n");
    out.raw("-R0\n");
    List<AttributeDefinition> user =
        db.attributes().userDefinitions().stream()
            .sorted(Comparator.comparingInt(AttributeDefinition::id))
            .toList();
    for (AttributeDefinition d : user) {
      out.raw("+A" + d.id() + "\n\"" + CBits.attributeBits(d.flags()) + ":" + d.name() + "\"\n");
    }
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && !x.hasFlag(Flag.GOING)) {
        out.raw("!" + i + "\n");
        object(x);
      }
    }
    out.raw("***END OF DUMP***\n");
  }

  /** {@code db_write_object}. */
  private void object(MushObject x) {
    out.putstring(x.getName());
    out.putref(x.getLocation());
    out.putref(x.getZone());
    out.putref(x.getContents());
    out.putref(x.getExits());
    out.putref(x.getLink());
    out.putref(x.getNext());
    AttributeValue lock = x.getAttribute(BuiltinAttributes.LOCK);
    out.putboolexp(db, lock == null ? null : lock.text());
    out.putref(x.getOwner());
    out.putref(x.getParent());
    out.putref(x.getPennies());
    for (int word : CBits.flagWords(x.getType(), x.getFlags())) {
      out.putref(word);
    }
    for (int word : CBits.powerWords(x.getPowers())) {
      out.putref(word);
    }
    for (Map.Entry<AttributeDefinition, AttributeValue> e : x.getAttributes().entrySet()) {
      int number = e.getKey().id();
      if (number <= 0
          || number == BuiltinAttributes.NAME.id()
          || number == BuiltinAttributes.LOCK.id()
          || number == CBits.A_LIST
          || number == BuiltinAttributes.MONEY.id()) {
        continue;
      }
      if (PatchAttributes.isPatchAttribute(e.getKey())) {
        // a production patch's built-in, under production's number for it
        number = PatchAttributes.cNumber(e.getKey());
      }
      out.raw(">" + number + "\n");
      out.putstring(encode(x, e.getValue()));
    }
    out.raw("<\n");
  }

  /** {@code atr_encode}: the owner and flags go into the text unless they're the defaults. */
  private static String encode(MushObject x, AttributeValue value) {
    DbRef owner = value.owner();
    int bits = CBits.attributeBits(value.flags());
    if ((owner == null || owner.equals(x.getOwner())) && bits == 0) {
      return value.text();
    }
    int number = owner == null ? x.getOwner().number() : owner.number();
    return CBits.ATR_INFO_CHAR + Integer.toString(number) + ":" + bits + ":" + value.text();
  }
}
