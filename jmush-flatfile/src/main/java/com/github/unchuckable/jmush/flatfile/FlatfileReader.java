package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.persist.AttributeRecord;
import com.github.unchuckable.jmush.persist.DefinitionRecord;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import com.github.unchuckable.jmush.persist.Snapshot;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * {@code db_rw.c}'s {@code db_read} for TinyMUSH 3.0 flatfiles (the {@code +T} header, as {@code
 * db_unload}/{@code dbconvert ... x} write them), into jmush's saved form. The header's version
 * flags say which fields an object record has; a {@code V_GDBM} file (attributes elsewhere) and the
 * other servers' formats C's converter knows (2.x, MUX, Penn, MUSE, MUD) are refused.
 *
 * <p>What C keeps outside the object fields is moved where jmush keeps it: an inline lock becomes
 * the {@code Lock} attribute in stored form, an inline or {@code Money}-attribute balance the
 * pennies, a {@code Name} attribute ({@code V_ATRNAME}) the name; C's internal {@code A_LIST} is
 * dropped, as C drops it when writing, and so is the {@code CONNECTED} flag, which C clears when
 * loading. Anything jmush can't represent is reported to {@code warnings} and left out.
 */
public final class FlatfileReader {

  // db.h's version flags
  static final int V_MASK = 0x000000ff;
  static final int V_ZONE = 0x00000100;
  static final int V_LINK = 0x00000200;
  static final int V_GDBM = 0x00000400;
  static final int V_ATRNAME = 0x00000800;
  static final int V_ATRKEY = 0x00001000;
  static final int V_PARENT = 0x00002000;
  static final int V_ATRMONEY = 0x00008000;
  static final int V_XFLAGS = 0x00010000;
  static final int V_POWERS = 0x00020000;
  static final int V_3FLAGS = 0x00040000;
  static final int V_QUOTED = 0x00080000;
  static final int V_TIMESTAMPS = 0x00200000;
  static final int V_VISUALATTRS = 0x00400000;

  private static final int A_LIST = 253;

  /** {@code ATR_INFO_CHAR}: an attribute value carrying its owner and flags starts with it. */
  private static final char ATR_INFO_CHAR = '\001';

  private final FlatfileInput in;
  private final Consumer<String> warnings;
  // attribute definitions as they are read (and as lock keys create them, like C's mkattr)
  private final Database names = new Database();
  private final TreeMap<Integer, ObjectRecord> objects = new TreeMap<>();

  private boolean headerSeen;
  private boolean readName = true;
  private boolean readZone;
  private boolean readLink;
  private boolean readKey = true;
  private boolean readParent;
  private boolean readMoney = true;
  private boolean readExtFlags;
  private boolean read3Flags;
  private boolean readPowers;
  private boolean quoted;
  private boolean readTimestamps;
  private boolean visualAttrs;

  private FlatfileReader(String text, Consumer<String> warnings) {
    this.in = new FlatfileInput(text);
    this.warnings = warnings;
  }

  /**
   * Reads a whole flatfile (its text as ISO-8859-1 characters).
   *
   * @throws FlatfileException if it isn't a TinyMUSH 3.0 flatfile or is damaged
   */
  public static Snapshot read(String text, Consumer<String> warnings) {
    return new FlatfileReader(text, warnings).read();
  }

  private Snapshot read() {
    while (true) {
      int c = in.getc();
      switch (c) {
        case '-' -> {
          // misc tags: -R (record number of players) and others, not kept
          in.getc();
          in.getstring(false);
        }
        case '+' -> header();
        case '!' -> object();
        case '*' -> {
          String marker = in.getstring(false);
          if (!marker.equals("**END OF DUMP***")) {
            throw error("bad end marker *" + marker);
          }
          return snapshot();
        }
        case FlatfileInput.EOF -> throw error("no ***END OF DUMP*** marker");
        default -> throw error("unexpected character '" + (char) c + "'");
      }
    }
  }

  private Snapshot snapshot() {
    List<DefinitionRecord> definitions = new ArrayList<>();
    for (AttributeDefinition d : names.attributes().userDefinitions()) {
      definitions.add(new DefinitionRecord(d.id(), d.name(), d.flags()));
    }
    return new Snapshot(definitions, new ArrayList<>(objects.values()), List.of());
  }

  private FlatfileException error(String message) {
    return new FlatfileException("line " + in.line() + ": " + message);
  }

  // --- the header ---

  private void header() {
    int c = in.getc();
    switch (c) {
      case 'T' -> {
        if (headerSeen) {
          warnings.accept("duplicate version header ignored");
          in.getstring(false);
          return;
        }
        headerSeen = true;
        int flags = in.getref();
        if ((flags & V_GDBM) != 0) {
          throw error(
              "the attributes are in a GDBM file: flatten it first (C's db_unload/dbconvert)");
        }
        readName = (flags & V_ATRNAME) == 0;
        readZone = (flags & V_ZONE) != 0;
        readLink = (flags & V_LINK) != 0;
        readKey = (flags & V_ATRKEY) == 0;
        readParent = (flags & V_PARENT) != 0;
        readMoney = (flags & V_ATRMONEY) == 0;
        readExtFlags = (flags & V_XFLAGS) != 0;
        read3Flags = (flags & V_3FLAGS) != 0;
        readPowers = (flags & V_POWERS) != 0;
        quoted = (flags & V_QUOTED) != 0;
        readTimestamps = (flags & V_TIMESTAMPS) != 0;
        visualAttrs = (flags & V_VISUALATTRS) != 0;
      }
      case 'V', 'X' ->
          throw error(
              "a "
                  + (c == 'V' ? "TinyMUSH 2.x" : "TinyMUX")
                  + " flatfile: convert it with TinyMUSH 3.0's dbconvert first");
      case 'S', 'N', 'F' -> in.getref(); // size, next attribute number, a free slot: recomputed
      case 'A' -> attributeDefinition();
      default -> {
        warnings.accept("line " + in.line() + ": unknown header +" + (char) c + " ignored");
        in.getstring(false);
      }
    }
  }

  /** {@code +A<number>}, then {@code "<flags>:<name>"}. */
  private void attributeDefinition() {
    int number = in.getref();
    String text = in.getstring(quoted);
    int i = 0;
    int bits = 0;
    if (!text.isEmpty() && CLocale.isDigit(text.charAt(0))) {
      while (i < text.length() && CLocale.isDigit(text.charAt(i))) {
        bits = bits * 10 + (text.charAt(i++) - '0');
      }
      i++; // the ':'
      if (visualAttrs) {
        // a TinyMUSH 3.1 file: VISUAL stands for "not ODARK"
        if ((bits & AttributeFlag.VISUAL.bit()) != 0) {
          bits &= ~AttributeFlag.VISUAL.bit();
        } else {
          bits |= AttributeFlag.ODARK.bit();
        }
      }
    } else {
      // C's vattr_flags default
      bits = AttributeFlag.ODARK.bit();
    }
    String name = i <= text.length() ? text.substring(i) : "";
    Set<AttributeFlag> flags = attributeFlags(bits, "attribute " + name);
    if (names.attributes().define(name, number, flags).filter(d -> d.id() == number).isEmpty()) {
      warnings.accept("attribute definition " + number + " '" + name + "' left out: invalid");
    }
  }

  private Set<AttributeFlag> attributeFlags(int bits, String what) {
    int[] unknown = new int[1];
    Set<AttributeFlag> flags = CBits.attributeFlags(bits, unknown);
    if (unknown[0] != 0) {
      warnings.accept(what + ": unknown attribute flag bits " + hex(unknown[0]) + " dropped");
    }
    return flags;
  }

  // --- objects ---

  private void object() {
    if (!headerSeen) {
      throw error("an object before the +T header (only TinyMUSH 3.0 flatfiles are read)");
    }
    int number = in.getref();
    if (number < 0) {
      throw error("object #" + number);
    }
    DbRef ref = DbRef.of(number);
    ObjectRecord.Builder record = ObjectRecord.builder().dbRef(ref);
    String name = readName ? in.getstring(quoted) : null;
    record.location(DbRef.of(in.getref()));
    record.zone(DbRef.of(readZone ? in.getref() : -1));
    record.contents(DbRef.of(in.getref()));
    record.exits(DbRef.of(in.getref()));
    record.link(DbRef.of(readLink ? in.getref() : -1));
    record.next(DbRef.of(in.getref()));
    String lock = null;
    if (readKey) {
      Boolexp key = getboolexp(ref);
      lock = key == null ? null : Boolexp.unparseStored(names, key);
    }
    DbRef owner = DbRef.of(in.getref());
    record.owner(owner);
    record.parent(DbRef.of(readParent ? in.getref() : -1));
    int pennies = readMoney ? in.getref() : 0;
    int[] words = new int[3];
    words[0] = in.getref();
    words[1] = readExtFlags ? in.getref() : 0;
    words[2] = read3Flags ? in.getref() : 0;
    ObjectType type = CBits.type(words[0]);
    if (type == null) {
      warnings.accept(
          ref + ": unknown object type " + (words[0] & CBits.TYPE_MASK) + ", made garbage");
      type = ObjectType.GARBAGE;
    }
    record.type(type);
    int[] unknown = new int[3];
    Set<Flag> flags = EnumSet.noneOf(Flag.class);
    flags.addAll(CBits.flags(words, unknown));
    for (int w = 0; w < 3; w++) {
      if (unknown[w] != 0) {
        warnings.accept(ref + ": unknown bits " + hex(unknown[w]) + " of flag word " + (w + 1));
      }
    }
    // c_Connected: nobody is connected after a load
    flags.remove(Flag.CONNECTED);
    record.flags(flags);
    Set<Power> powers = EnumSet.noneOf(Power.class);
    if (readPowers) {
      int[] powerWords = {in.getref(), in.getref()};
      int[] unknownPowers = new int[2];
      powers.addAll(CBits.powers(powerWords, unknownPowers));
      for (int w = 0; w < 2; w++) {
        if (unknownPowers[w] != 0) {
          warnings.accept(
              ref + ": unknown bits " + hex(unknownPowers[w]) + " of power word " + (w + 1));
        }
      }
    }
    record.powers(powers);
    if (readTimestamps) {
      in.getref(); // access time
      in.getref(); // modification time
    }
    List<AttributeRecord> attributes = new ArrayList<>();
    if (lock != null) {
      // atr_add_raw(i, A_LOCK, ...) comes before the attribute list
      attributes.add(new AttributeRecord(BuiltinAttributes.LOCK.id(), lock, null, Set.of()));
    }
    int[] money = {pennies};
    String[] attrName = {null};
    attributeList(ref, attributes, money, attrName);
    record.pennies(money[0]);
    if (!readName) {
      name = attrName[0];
    }
    record.name(name == null ? "" : name);
    record.attributes(attributes);
    if (objects.put(number, record.build()) != null) {
      warnings.accept(ref + " appears twice: the later one kept");
    }
  }

  /** {@code get_list}: {@code >number} and the value, up to {@code <}. */
  private void attributeList(DbRef ref, List<AttributeRecord> into, int[] money, String[] name) {
    while (true) {
      int c = in.getc();
      switch (c) {
        case '>' -> {
          int number = in.getref();
          String raw = in.getstring(quoted);
          if (number <= 0) {
            continue; // C discards these silently
          }
          if (number == BuiltinAttributes.MONEY.id()) {
            if (!readMoney) {
              money[0] = CNumbers.atoi(raw);
            }
          } else if (number == BuiltinAttributes.NAME.id() && !readName) {
            name[0] = raw;
          } else if (number == A_LIST) {
            // internal: C never writes it
          } else if (names.attributes().byId(number).isEmpty()) {
            warnings.accept(ref + ": value of undefined attribute " + number + " left out");
          } else if (!raw.isEmpty()) {
            // (atr_add_raw of an empty value clears it)
            AttributeRecord value = decode(ref, number, raw);
            into.removeIf(a -> a.attribute() == number);
            into.add(value);
          }
        }
        case '<' -> {
          if (in.peek() == '\n') {
            in.getc();
          }
          return;
        }
        case '\n' -> {
          // stray newlines between values
        }
        default -> throw error(ref + ": bad attribute list character '" + (char) c + "'");
      }
    }
  }

  /**
   * {@code atr_decode}: a value starting with {@code ATR_INFO_CHAR} carries {@code owner:flags:}
   * before its text. An owner of {@code -1} is the object's owner (no explicit owner); a malformed
   * prefix leaves text as C would read it.
   */
  private AttributeRecord decode(DbRef ref, int number, String raw) {
    if (raw.charAt(0) != ATR_INFO_CHAR) {
      return new AttributeRecord(number, raw, null, Set.of());
    }
    int i = 1;
    boolean negative = false;
    if (i < raw.length() && raw.charAt(i) == '-') {
      negative = true;
      i++;
    }
    int owner = 0;
    while (i < raw.length() && CLocale.isDigit(raw.charAt(i))) {
      owner = owner * 10 + (raw.charAt(i++) - '0');
    }
    if (negative) {
      owner = -owner;
    }
    if (i >= raw.length() || raw.charAt(i++) != ':') {
      // C returns the whole value, prefix and all
      return new AttributeRecord(number, raw, null, Set.of());
    }
    int bits = 0;
    while (i < raw.length() && CLocale.isDigit(raw.charAt(i))) {
      bits = bits * 10 + (raw.charAt(i++) - '0');
    }
    if (i >= raw.length() || raw.charAt(i++) != ':') {
      // C copies from after the bad delimiter, with no owner and no flags
      return new AttributeRecord(number, raw.substring(Math.min(i, raw.length())), null, Set.of());
    }
    Set<AttributeFlag> flags = attributeFlags(bits, ref + " attribute " + number);
    return new AttributeRecord(
        number, raw.substring(i), owner == -1 ? null : DbRef.of(owner), flags);
  }

  // --- locks ---

  /** {@code getboolexp}: a key, its newline, and the extra newline 3.0 writes. */
  private Boolexp getboolexp(DbRef ref) {
    Boolexp b = getboolexp1(ref);
    if (in.getc() != '\n') {
      throw error(ref + ": bad lock");
    }
    int c = in.getc();
    if (c != '\n') {
      in.ungetc(c);
    }
    return b;
  }

  private Boolexp getboolexp1(DbRef ref) {
    int c = in.getc();
    switch (c) {
      case '\n' -> {
        in.ungetc(c);
        return null;
      }
      case FlatfileInput.EOF -> throw error(ref + ": the file ends in a lock");
      case '(' -> {
        c = in.getc();
        Boolexp b;
        switch (c) {
          case '!' -> b = new Boolexp.Not(getboolexp1(ref));
          case '@' -> b = new Boolexp.Indirect(constant(ref, getboolexp1(ref)));
          case '=' -> b = new Boolexp.Is(getboolexp1(ref));
          case '+' -> b = new Boolexp.Carry(getboolexp1(ref));
          case '$' -> b = new Boolexp.Owner(constant(ref, getboolexp1(ref)));
          default -> {
            in.ungetc(c);
            Boolexp left = getboolexp1(ref);
            c = nextSkippingNewline();
            if (c == '&') {
              b = new Boolexp.And(left, getboolexp1(ref));
            } else if (c == '|') {
              b = new Boolexp.Or(left, getboolexp1(ref));
            } else {
              throw error(ref + ": bad lock operator '" + (char) c + "'");
            }
          }
        }
        if (nextSkippingNewline() != ')') {
          throw error(ref + ": a lock's ( isn't closed");
        }
        return b;
      }
      case '-' -> {
        // the obsolete NOTHING key
        while ((c = in.getc()) != '\n') {
          if (c == FlatfileInput.EOF) {
            throw error(ref + ": the file ends in a lock");
          }
        }
        in.ungetc(c);
        return null;
      }
      case '"' -> {
        in.ungetc(c);
        String attribute = in.getstring(true);
        c = in.getc();
        if (c != ':' && c != '/') {
          throw error(ref + ": a quoted lock attribute without a key");
        }
        return attributeKey(ref, attribute, in.getstring(true), c == '/');
      }
      default -> {
        in.ungetc(c);
        if (CLocale.isDigit((char) c)) {
          int number = 0;
          while (CLocale.isDigit((char) (c = in.getc()))) {
            number = number * 10 + (c - '0');
          }
          in.ungetc(c);
          return new Boolexp.Const(DbRef.of(number));
        }
        if (!CLocale.isAlpha((char) c)) {
          throw error(ref + ": bad lock character '" + (char) c + "'");
        }
        StringBuilder attribute = new StringBuilder();
        while ((c = in.getc()) != FlatfileInput.EOF && c != '\n' && c != ':' && c != '/') {
          attribute.append((char) c);
        }
        if (c != ':' && c != '/') {
          throw error(ref + ": lock attribute " + attribute + " without a key");
        }
        boolean evaluate = c == '/';
        StringBuilder key = new StringBuilder();
        while ((c = in.getc()) != FlatfileInput.EOF
            && c != '\n'
            && c != ')'
            && c != '|'
            && c != '&') {
          key.append((char) c);
        }
        if (c == FlatfileInput.EOF) {
          throw error(ref + ": the file ends in a lock");
        }
        in.ungetc(c);
        return attributeKey(ref, attribute.toString(), key.toString(), evaluate);
      }
    }
  }

  private int nextSkippingNewline() {
    int c = in.getc();
    return c == '\n' ? in.getc() : c;
  }

  private Boolexp.Const constant(DbRef ref, Boolexp b) {
    if (b instanceof Boolexp.Const constant) {
      return constant;
    }
    throw error(ref + ": an @ or $ lock of something other than an object");
  }

  /** An attribute key; like C's {@code mkattr}, an unknown name is defined. */
  private Boolexp attributeKey(DbRef ref, String name, String key, boolean evaluate) {
    AttributeDefinition definition =
        names
            .attributes()
            .getOrCreate(name)
            .orElseThrow(() -> error(ref + ": bad lock attribute name " + name));
    return new Boolexp.Attr(definition, definition.id(), key, evaluate);
  }

  private static String hex(int bits) {
    return String.format("0x%08x", bits);
  }
}
