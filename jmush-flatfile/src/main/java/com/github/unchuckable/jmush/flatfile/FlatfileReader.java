package com.github.unchuckable.jmush.flatfile;

import static com.github.unchuckable.jmush.model.PatchAttributes.isPatchAttribute;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.flatfile.api.FlatfileInput;
import com.github.unchuckable.jmush.flatfile.api.ImportContext;
import com.github.unchuckable.jmush.flatfile.api.LockReader;
import com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.PatchAttributes;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.persist.AttributeRecord;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.Snapshot;
import com.github.unchuckable.jmush.persist.Snapshots;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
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
  static final int V_TQUOTAS = 0x00100000;
  static final int V_TIMESTAMPS = 0x00200000;
  static final int V_VISUALATTRS = 0x00400000;

  private final FlatfileInput in;
  private final Consumer<String> warnings;
  // attribute definitions as they are read (and as lock keys create them, like C's mkattr)
  private final Database names = new Database();
  private final TreeMap<Integer, ObjectRecord> objects = new TreeMap<>();
  private final LockReader locks;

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
  private boolean typedQuotas;

  private FlatfileReader(String text, Consumer<String> warnings) {
    this.in = new FlatfileInput(text);
    this.warnings = warnings;
    this.locks = new LockReader(in, names, this::error);
  }

  /**
   * Reads a whole flatfile (its text as ISO-8859-1 characters).
   *
   * @throws FlatfileException if it isn't a TinyMUSH 3.0 flatfile or is damaged
   */
  public static Snapshot read(String text, Consumer<String> warnings) {
    return read(text, Map.of(), warnings);
  }

  /**
   * Reads a whole flatfile and, in the map's order, each converter's module file (all as ISO-8859-1
   * characters) into a snapshot with those modules' sections.
   *
   * @throws FlatfileException if one isn't what TinyMUSH 3.0 writes, or is damaged
   */
  public static Snapshot read(
      String text, Map<ModuleFileConverter, String> moduleFiles, Consumer<String> warnings) {
    FlatfileReader reader = new FlatfileReader(text, warnings);
    reader.read();
    ImportContext context = new ImportContext(reader.names, reader.objects, warnings);
    List<Section> sections = new ArrayList<>();
    for (Map.Entry<ModuleFileConverter, String> e : moduleFiles.entrySet()) {
      Section section = e.getKey().read(e.getValue(), context);
      if (!section.name().equals(e.getKey().name())) {
        throw new FlatfileException(
            e.getKey().name() + "'s converter made a section named " + section.name());
      }
      sections.add(section);
    }
    // after the modules: their lock keys may define attribute names
    return reader.snapshot(sections);
  }

  private void read() {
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
          return;
        }
        case FlatfileInput.EOF -> throw error("no ***END OF DUMP*** marker");
        default -> throw error("unexpected character '" + (char) c + "'");
      }
    }
  }

  private Snapshot snapshot(List<Section> sections) {
    return new Snapshot(Snapshots.definitions(names), new ArrayList<>(objects.values()), sections);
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
        typedQuotas = (flags & V_TQUOTAS) != 0;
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
      i = digitsEnd(text, 0);
      bits = CNumbers.atoi(text, 0, i);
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
    CBits.Decoded<AttributeFlag> flags = CBits.attributeFlags(bits);
    if (flags.unknown()[0] != 0) {
      warnings.accept(
          what + ": unknown attribute flag bits " + hex(flags.unknown()[0]) + " dropped");
    }
    return flags.values();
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
    CBits.Decoded<Flag> decoded = CBits.flags(words);
    Set<Flag> flags = EnumSet.noneOf(Flag.class);
    flags.addAll(decoded.values());
    for (int w = 0; w < 3; w++) {
      if (decoded.unknown()[w] != 0) {
        warnings.accept(
            ref + ": unknown bits " + hex(decoded.unknown()[w]) + " of flag word " + (w + 1));
      }
    }
    // c_Connected: nobody is connected after a load
    flags.remove(Flag.CONNECTED);
    record.flags(flags);
    Set<Power> powers = EnumSet.noneOf(Power.class);
    if (readPowers) {
      CBits.Decoded<Power> decodedPowers = CBits.powers(new int[] {in.getref(), in.getref()});
      powers.addAll(decodedPowers.values());
      for (int w = 0; w < 2; w++) {
        if (decodedPowers.unknown()[w] != 0) {
          warnings.accept(
              ref
                  + ": unknown bits "
                  + hex(decodedPowers.unknown()[w])
                  + " of power word "
                  + (w + 1));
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
    Specials specials = attributeList(ref, attributes);
    if (!typedQuotas && type == ObjectType.PLAYER) {
      fixTypedQuotas(attributes);
    }
    record.pennies(specials.money() != null ? specials.money() : pennies);
    if (!readName) {
      name = specials.name();
    }
    record.name(name == null ? "" : name);
    record.attributes(attributes);
    if (objects.put(number, record.build()) != null) {
      warnings.accept(ref + " appears twice: the later one kept");
    }
  }

  /**
   * {@code fix_typed_quotas}, which {@code dbconvert} runs on a file without typed quotas: a
   * player's {@code Quota} (default 1) and {@code RQuota} (default 0) become five copies of
   * themselves, one per slot. ({@code RQuota}'s typed slots come out wrong, as in C; {@code
   * @quota/fix} repairs them.)
   */
  private static void fixTypedQuotas(List<AttributeRecord> attributes) {
    explode(attributes, BuiltinAttributes.QUOTA.id(), "1");
    explode(attributes, BuiltinAttributes.RQUOTA.id(), "0");
  }

  /** {@code atr_add_raw(i, attr, "<v> <v> <v> <v> <v>")}: in place, else appended. */
  private static void explode(List<AttributeRecord> attributes, int attribute, String fallback) {
    for (int i = 0; i < attributes.size(); i++) {
      AttributeRecord a = attributes.get(i);
      if (a.attribute() == attribute) {
        String v = a.text().isEmpty() ? fallback : a.text();
        attributes.set(
            i, new AttributeRecord(attribute, String.join(" ", v, v, v, v, v), null, Set.of()));
        return;
      }
    }
    String v = fallback;
    attributes.add(new AttributeRecord(attribute, String.join(" ", v, v, v, v, v), null, Set.of()));
  }

  /**
   * The values an attribute list holds that aren't attributes in jmush: the money and the name, as
   * files without inline ones keep them; null where the list has none.
   */
  private record Specials(Integer money, String name) {}

  /** {@code get_list}: {@code >number} and the value, up to {@code <}. */
  private Specials attributeList(DbRef ref, List<AttributeRecord> into) {
    Integer money = null;
    String name = null;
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
              money = CNumbers.atoi(raw);
            }
          } else if (number == BuiltinAttributes.NAME.id() && !readName) {
            name = raw;
          } else if (number == CBits.A_LIST) {
            // internal: C never writes it
          } else if (PatchAttributes.forCNumber(number).isPresent()) {
            // a production patch's built-in, kept under jmush's id for it
            store(ref, PatchAttributes.forCNumber(number).get().id(), raw, into);
          } else if (names.attributes().byId(number).filter(d -> !isPatchAttribute(d)).isEmpty()) {
            // (jmush's own ids for the patch attributes are no C numbers)
            warnings.accept(ref + ": value of undefined attribute " + number + " left out");
          } else {
            store(ref, number, raw, into);
          }
        }
        case '<' -> {
          if (in.peek() == '\n') {
            in.getc();
          }
          return new Specials(money, name);
        }
        case '\n' -> {
          // stray newlines between values
        }
        default -> throw error(ref + ": bad attribute list character '" + (char) c + "'");
      }
    }
  }

  /** {@code atr_add_raw}: the value replaces the attribute's, and an empty value clears it. */
  private void store(DbRef ref, int attribute, String raw, List<AttributeRecord> into) {
    into.removeIf(a -> a.attribute() == attribute);
    if (!raw.isEmpty()) {
      into.add(decode(ref, attribute, raw));
    }
  }

  /**
   * {@code atr_decode}: a value starting with {@code ATR_INFO_CHAR} carries {@code owner:flags:}
   * before its text. An owner of {@code -1} is the object's owner (no explicit owner); a malformed
   * prefix leaves text as C would read it.
   */
  private AttributeRecord decode(DbRef ref, int number, String raw) {
    if (raw.charAt(0) != CBits.ATR_INFO_CHAR) {
      return new AttributeRecord(number, raw, null, Set.of());
    }
    int i = 1;
    boolean negative = false;
    if (i < raw.length() && raw.charAt(i) == '-') {
      negative = true;
      i++;
    }
    int end = digitsEnd(raw, i);
    int owner = CNumbers.atoi(raw, i, end);
    i = end;
    if (negative) {
      owner = -owner;
    }
    if (i >= raw.length() || raw.charAt(i++) != ':') {
      // C returns the whole value, prefix and all
      return new AttributeRecord(number, raw, null, Set.of());
    }
    end = digitsEnd(raw, i);
    int bits = CNumbers.atoi(raw, i, end);
    i = end;
    if (i >= raw.length() || raw.charAt(i++) != ':') {
      // C copies from after the bad delimiter, with no owner and no flags
      return new AttributeRecord(number, raw.substring(Math.min(i, raw.length())), null, Set.of());
    }
    Set<AttributeFlag> flags = attributeFlags(bits, ref + " attribute " + number);
    return new AttributeRecord(
        number, raw.substring(i), owner == -1 ? null : DbRef.of(owner), flags);
  }

  /** Where the run of digits starting at {@code from} ends. */
  private static int digitsEnd(String s, int from) {
    int i = from;
    while (i < s.length() && CLocale.isDigit(s.charAt(i))) {
      i++;
    }
    return i;
  }

  // --- locks ---

  /** {@code getboolexp}: a key, its newline, and the extra newline 3.0 writes. */
  private Boolexp getboolexp(DbRef ref) {
    Boolexp b = locks.getboolexp1(ref.toString());
    if (in.getc() != '\n') {
      throw error(ref + ": bad lock");
    }
    int c = in.getc();
    if (c != '\n') {
      in.ungetc(c);
    }
    return b;
  }

  private static String hex(int bits) {
    return String.format("0x%08x", bits);
  }
}
