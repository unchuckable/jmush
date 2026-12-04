import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regenerates {@code jmush-core/src/main/java/.../model/BuiltinAttributes.java} from a TinyMUSH source tree:
 * the {@code attr[]} table in {@code db.c} plus the {@code A_*}/{@code AF_*} numbers in {@code
 * attrs.h}.
 *
 * <p>Usage, from the repository root: {@code java tools/GenerateBuiltinAttributes.java
 * ../tinymush/src > jmush-core/src/main/java/com/github/unchuckable/jmush/model/BuiltinAttributes.java}, then
 * {@code mvn spotless:apply}. Fails loudly on any table entry it can't resolve, rather than
 * silently dropping it.
 */
public class GenerateBuiltinAttributes {

  private static final Pattern DEFINE =
      Pattern.compile("^#define\\s+(A_\\w+)\\s+(\\d+)", Pattern.MULTILINE);
  private static final Pattern FLAG_DEFINE =
      Pattern.compile("^#define\\s+(AF_\\w+)\\s+(0x[0-9a-fA-F]+)", Pattern.MULTILINE);
  private static final Pattern ENTRY =
      Pattern.compile(
          "\\{\\s*\"([^\"]+)\"\\s*,\\s*([A-Z_0-9+ \\t]+?)\\s*,\\s*([A-Z_|0-9 \\t\\n]+?)\\s*,"
              + "\\s*([A-Za-z_]+)\\s*\\}");
  private static final Pattern NUMBER = Pattern.compile("^(A_\\w+)(?:\\s*\\+\\s*(\\d+))?$");

  private record Entry(String name, String constant, int number, List<String> flags) {}

  public static void main(String[] args) throws IOException {
    if (args.length != 1) {
      System.err.println("usage: java tools/GenerateBuiltinAttributes.java <tinymush-src-dir>");
      System.exit(2);
    }
    Path src = Path.of(args[0]);
    String attrsH = Files.readString(src.resolve("attrs.h"));
    String dbC = Files.readString(src.resolve("db.c"));

    Map<String, Integer> numbers = new HashMap<>();
    Matcher d = DEFINE.matcher(attrsH);
    while (d.find()) {
      numbers.put(d.group(1), Integer.parseInt(d.group(2)));
    }
    Set<String> flagNames = new LinkedHashSet<>();
    Matcher f = FLAG_DEFINE.matcher(attrsH);
    while (f.find()) {
      flagNames.add(f.group(1));
    }

    int start = dbC.indexOf("ATTR attr[] =");
    int end = dbC.indexOf("{NULL", start);
    if (start < 0 || end < 0) {
      throw new IllegalStateException("attr[] table not found in db.c");
    }
    String table = dbC.substring(start, end);
    if (table.contains("#if")) {
      throw new IllegalStateException("attr[] table contains #if sections; handle them first");
    }

    List<Entry> entries = new ArrayList<>();
    Matcher e = ENTRY.matcher(table);
    while (e.find()) {
      String numberExpr = e.group(2).trim();
      Matcher n = NUMBER.matcher(numberExpr);
      if (!n.matches() || !numbers.containsKey(n.group(1))) {
        throw new IllegalStateException("unresolvable attribute number: " + numberExpr);
      }
      int offset = n.group(2) == null ? 0 : Integer.parseInt(n.group(2));
      int number = numbers.get(n.group(1)) + offset;
      String constant =
          n.group(1).equals("A_VA") && offset > 0
              ? "V" + (char) ('A' + offset)
              : n.group(1).substring(2);
      List<String> flags = new ArrayList<>();
      for (String flag : e.group(3).split("\\|")) {
        String trimmed = flag.trim();
        if (trimmed.isEmpty() || trimmed.equals("0")) {
          continue;
        }
        if (!flagNames.contains(trimmed)) {
          throw new IllegalStateException("unknown attribute flag: " + trimmed);
        }
        flags.add(trimmed.substring(3));
      }
      entries.add(new Entry(e.group(1), constant, number, flags));
    }
    long rawEntries = table.chars().filter(c -> c == '{').count() - 1;
    if (entries.size() != rawEntries) {
      throw new IllegalStateException(
          "parsed " + entries.size() + " of " + rawEntries + " table entries");
    }
    entries.sort((a, b) -> Integer.compare(a.number(), b.number()));

    StringBuilder out = new StringBuilder();
    out.append(HEADER.replace("@COUNT@", Integer.toString(entries.size())));
    for (Entry entry : entries) {
      out.append("  public static final AttributeDefinition ")
          .append(entry.constant())
          .append(" =\n      builtin(")
          .append(entry.number())
          .append(", \"")
          .append(entry.name())
          .append('"');
      for (String flag : entry.flags()) {
        out.append(", AttributeFlag.").append(flag);
      }
      out.append(");\n\n");
    }
    out.append(FOOTER);
    System.out.print(out);
  }

  private static final String HEADER = """
package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

/**
 * The predefined attributes: {@code db.c}'s {@code attr[]} table, with numbers from {@code
 * attrs.h}. <b>Generated</b> by {@code tools/GenerateBuiltinAttributes.java} from the 3.0-p4
 * sources ({@value #COUNT} entries) -- regenerate rather than hand-edit if the reference changes;
 * constants are named after the C {@code A_*} macros ({@code A_VA + n} as {@code VA}-{@code VZ}), so
 * ported C code reads the same.
 *
 * <p>Display names keep C's mixed case ({@code Desc}, {@code ChownLock}); lookup by name is
 * case-insensitive (see {@link AttributeTable}). The number is the definition's stable {@link
 * AttributeDefinition#id() id}, used only for persistence and import.
 */
public final class BuiltinAttributes {

  /** Number of predefined attributes in the 3.0-p4 table. */
  public static final int COUNT = @COUNT@;

  private static final List<AttributeDefinition> ALL_MUTABLE = new ArrayList<>();

""";

  private static final String FOOTER = """
  /** Every predefined attribute, in id order. */
  public static final List<AttributeDefinition> ALL = Collections.unmodifiableList(ALL_MUTABLE);

  private static AttributeDefinition builtin(int id, String name, AttributeFlag... flags) {
    EnumSet<AttributeFlag> set = EnumSet.noneOf(AttributeFlag.class);
    Collections.addAll(set, flags);
    AttributeDefinition definition = new AttributeDefinition(id, name, set);
    ALL_MUTABLE.add(definition);
    return definition;
  }

  /**
   * The {@code V<letter>} attribute ({@code VA}-{@code VZ}, ids 100-125) for {@code %v<letter>}.
   *
   * @throws IllegalArgumentException if {@code letter} isn't an ASCII letter
   */
  public static AttributeDefinition variable(char letter) {
    char upper = CLocale.toUpper(letter);
    if (upper < 'A' || upper > 'Z') {
      throw new IllegalArgumentException("Not a variable-attribute letter: " + letter);
    }
    return VARIABLES[upper - 'A'];
  }

  private static final AttributeDefinition[] VARIABLES = {
    VA, VB, VC, VD, VE, VF, VG, VH, VI, VJ, VK, VL, VM, VN, VO, VP, VQ, VR, VS, VT, VU, VV, VW, VX,
    VY, VZ
  };

  private BuiltinAttributes() {
    // static holder, do not instantiate
  }
}
""";
}
