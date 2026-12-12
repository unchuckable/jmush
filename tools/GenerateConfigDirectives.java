import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regenerates the TinyMUSH config-directive catalog ({@code
 * jmush-core/src/main/resources/com/github/unchuckable/jmush/config/tinymush-directives.tsv}) from a source
 * tree's {@code conf.c}: every {@code conftable} entry's name, handler, the description C carries
 * for it (boolean directives' help text, an alias directive's kind), who may read it ({@code
 * rperms}, for {@code config()}) and set it ({@code flags}, for {@code @admin}), its {@code extra}
 * argument (the buffer size {@code cf_string}
 * truncates to, the cap {@code cf_int} checks -- resolved to a number through {@code alloc.h}'s
 * buffer sizes where it is one) and, where {@code cf_init} assigns a simple literal, its default.
 * Read by {@code ConfigDirectives}.
 *
 * <p>Usage, from the repository root: {@code java tools/GenerateConfigDirectives.java
 * ../tinymush/src > jmush-core/src/main/resources/com/github/unchuckable/jmush/config/tinymush-directives.tsv}.
 * Fails on any table entry it can't parse, and names the marker it couldn't find.
 */
public class GenerateConfigDirectives {

  private static final Pattern ENTRY =
      Pattern.compile(
          "\\{\\(char \\*\\)\"([^\"]+)\",\\s*(\\w+),\\s*([^,]+),\\s*([^,]+),\\s*([^,]+),\\s*(.*)\\},?\\s*$");
  private static final Pattern FIELD = Pattern.compile("&?mudconf\\.(\\w+)");
  private static final Pattern INIT =
      Pattern.compile("^\\s*mudconf\\.(\\w+)\\s*=\\s*([^;]+);", Pattern.MULTILINE);
  private static final Pattern INIT_STRING =
      Pattern.compile(
          "^\\s*StringCopy\\(mudconf\\.(\\w+),\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\);", Pattern.MULTILINE);
  private static final Pattern DEFINE =
      Pattern.compile("^#define\\s+(\\w+)\\s+(-?\\d+)\\b", Pattern.MULTILINE);
  private static final Pattern EXPRESSION =
      Pattern.compile("(\\w+)(?:\\s*([-+])\\s*(\\d+))?");

  public static void main(String[] args) throws IOException {
    if (args.length != 1) {
      System.err.println("usage: java tools/GenerateConfigDirectives.java <tinymush-src-dir>");
      System.exit(2);
    }
    Path src = Path.of(args[0]);
    String conf = Files.readString(src.resolve("conf.c"));
    Map<String, Integer> sizes = bufferSizes(Files.readString(src.resolve("alloc.h")));

    int init = require(conf, conf.indexOf("cf_init)"), "cf_init()");
    int initEnd = require(conf, conf.indexOf("\n}\n", init), "the end of cf_init()");
    String initBody = conf.substring(init, initEnd);
    Map<String, String> defaults = new HashMap<>();
    Matcher i = INIT.matcher(initBody);
    while (i.find()) {
      String value = clean(i.group(2));
      // a chained assignment (a = b = c = 20): every field in it gets the last value
      String[] chain = value.split("\\s*=\\s*");
      String last = chain[chain.length - 1];
      defaults.putIfAbsent(i.group(1), last);
      for (int k = 0; k < chain.length - 1; k++) {
        if (chain[k].startsWith("mudconf.")) {
          defaults.putIfAbsent(chain[k].substring("mudconf.".length()), last);
        }
      }
    }
    Matcher s = INIT_STRING.matcher(initBody);
    while (s.find()) {
      defaults.putIfAbsent(s.group(1), "\"" + s.group(2) + "\"");
    }

    int start = require(conf, conf.indexOf("CONF conftable[] = {"), "CONF conftable[] = {");
    int end = require(conf, conf.indexOf("{ NULL", start), "conftable's { NULL terminator");
    List<String> rows = new ArrayList<>();
    // a directive conftable lists twice is in both branches of an #ifdef (have_comsys under
    // USE_COMSYS, have_mailer under USE_MAIL): the first, the "#ifdef" branch, is the build the
    // oracle is (-DUSE_COMSYS -DUSE_MAIL)
    java.util.Set<String> seen = new java.util.HashSet<>();
    for (String line : conf.substring(start, end).split("\n")) {
      if (!line.startsWith("{(char *)")) {
        continue;
      }
      Matcher m = ENTRY.matcher(line.trim());
      if (!m.matches()) {
        throw new IllegalStateException("unparseable conftable entry: " + line);
      }
      if (!seen.add(m.group(1))) {
        continue;
      }
      String extra = clean(m.group(6));
      String description = "";
      if (extra.startsWith("(long)\"")) {
        // C's escapes stay escaped (the file is tab-separated); ConfigDirectives undoes them
        description = extra.substring(7, extra.lastIndexOf('"'));
        extra = ""; // the description column has it
      } else {
        extra = resolve(extra, sizes);
      }
      Matcher f = FIELD.matcher(m.group(5));
      String field = f.find() ? f.group(1) : "";
      String dflt = defaults.getOrDefault(field, "");
      rows.add(
          String.join(
              "\t",
              m.group(1),
              m.group(2),
              field,
              clean(dflt),
              clean(description),
              clean(m.group(4)),
              extra,
              clean(m.group(3))));
    }
    if (rows.isEmpty()) {
      throw new IllegalStateException("no conftable entries found in conf.c");
    }
    StringBuilder out = new StringBuilder();
    out.append("# Generated by tools/GenerateConfigDirectives.java from conf.c; do not edit.\n");
    out.append(
        "# name\thandler\tmudconf field\tdefault (cf_init)\tdescription\tread access\textra\tset"
            + " access\n");
    for (String row : rows) {
      out.append(row).append('\n');
    }
    System.out.print(out);
  }

  /** {@code index}, or a clear failure naming the {@code marker} that wasn't found. */
  private static int require(String source, int index, String marker) {
    if (index < 0) {
      throw new IllegalStateException("conf.c changed shape: " + marker + " not found");
    }
    return index;
  }

  /** {@code alloc.h}'s numeric {@code #define}s outside comments ({@code LBUF_SIZE} etc.). */
  private static Map<String, Integer> bufferSizes(String allocH) {
    String code = allocH.replaceAll("(?s)/\\*.*?\\*/", "");
    Map<String, Integer> sizes = new HashMap<>();
    Matcher d = DEFINE.matcher(code);
    while (d.find()) {
      sizes.putIfAbsent(d.group(1), Integer.parseInt(d.group(2)));
    }
    if (!sizes.containsKey("SBUF_SIZE")) {
      throw new IllegalStateException("alloc.h changed shape: SBUF_SIZE not found");
    }
    return sizes;
  }

  /**
   * {@code extra} as a number where it is a literal or a buffer size, optionally plus or minus a
   * literal ({@code MBUF_SIZE - 2}); anything else (a name table, a flag) as written.
   */
  private static String resolve(String extra, Map<String, Integer> sizes) {
    Matcher m = EXPRESSION.matcher(extra);
    if (!m.matches()) {
      return extra;
    }
    Integer base =
        m.group(1).matches("\\d+") ? Integer.valueOf(m.group(1)) : sizes.get(m.group(1));
    if (base == null) {
      return extra;
    }
    int offset = m.group(2) == null ? 0 : Integer.parseInt(m.group(3));
    return Integer.toString("-".equals(m.group(2)) ? base - offset : base + offset);
  }

  /** One line, no tabs: TSV-safe (multi-line C defaults are joined with single spaces). */
  private static String clean(String s) {
    return s.replaceAll("\\s+", " ").trim();
  }
}
