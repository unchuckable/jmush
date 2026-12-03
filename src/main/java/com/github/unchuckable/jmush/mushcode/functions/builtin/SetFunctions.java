package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.checkArgRange;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.list2arr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.osepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;

import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.CNumbers;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * Sorting and set functions ({@code sort}, {@code setunion}, {@code setinter}, {@code setdiff}) --
 * ports of {@code functions.c}'s {@code do_asort}/{@code autodetect_list}/{@code handle_sets}.
 *
 * <p>Ordering of equal keys is part of the compatibility surface: in numeric/dbref/float mode
 * distinct strings can share a key ({@code 1}/{@code 01}/{@code +1}), and C's order for them is
 * whatever glibc's {@code qsort} produces. On the oracle (glibc 2.39) that's a stable merge sort
 * (verified on 300- and 500-element lists with many equal keys), so jmush uses the stable {@code
 * List.sort}, which gives identical output for any consistent comparator. <b>Caveat:</b> glibc's
 * {@code qsort} isn't guaranteed stable across versions; a production server whose {@code qsort}
 * isn't could order equal-key elements differently, and no implementation could match that
 * reliably. Float sorting with NaN is a deliberate divergence, see {@link #compareFloat}.
 */
public final class SetFunctions {

  /** C's {@code list2arr} bound for {@code sort()} ({@code LBUF_SIZE / 2}). */
  private static final int SORT_MAX_ELEMENTS = Lbuf.SIZE / 2;

  /** C's {@code list2arr} bound for the set functions ({@code LBUF_SIZE}). */
  private static final int SET_MAX_ELEMENTS = Lbuf.SIZE;

  private SetFunctions() {
    // static provider class, do not instantiate
  }

  // ListType and sortList are package-private for SetFunctionsTest
  enum ListType {
    ALPHANUM,
    NUMERIC,
    DBREF,
    FLOAT
  }

  /**
   * {@code sort(list[, type[, sep[, osep]]])}. {@code type}'s first letter (case-insensitive) picks
   * {@code d}bref, {@code n}umeric ({@code atoi}), {@code f}loat ({@code aton}) or, for anything
   * else non-empty, alphanumeric ({@code strcmp}) order; empty or absent autodetects (see {@link
   * #autodetect}). Joined with {@code osep} (default {@code sep}). Zero arguments is {@code ""}
   * before the 1-4 range check.
   */
  @MushFunction(name = "sort")
  public static Value sort(ExecutionContext ctx, List<Value> args) {
    if (args.isEmpty()) {
      return Value.of("");
    }
    checkArgRange("SORT", args, 1, 4);
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    List<String> items = list2arr(args.get(0).asString(), sep, SORT_MAX_ELEMENTS);
    ListType type = listType(args, 1, items);
    List<String> sorted = sortList(items, type);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < sorted.size(); i++) {
      if (i > 0) {
        appendSafeSep(out, osep);
      }
      appendSafeStr(out, sorted.get(i));
    }
    return Value.of(out.toString());
  }

  /**
   * {@code setunion(list1, list2[, sep[, osep]])}: every distinct element of either list, sorted
   * alphanumerically.
   */
  @MushFunction(name = "setunion", minArgs = 2, maxArgs = 4)
  public static Value setunion(ExecutionContext ctx, List<Value> args) {
    return handleSets(args, SetOp.UNION);
  }

  /** {@code setinter(list1, list2[, sep[, osep]])}: the distinct elements in both lists. */
  @MushFunction(name = "setinter", minArgs = 2, maxArgs = 4)
  public static Value setinter(ExecutionContext ctx, List<Value> args) {
    return handleSets(args, SetOp.INTERSECT);
  }

  /** {@code setdiff(list1, list2[, sep[, osep]])}: the distinct elements of list1 not in list2. */
  @MushFunction(name = "setdiff", minArgs = 2, maxArgs = 4)
  public static Value setdiff(ExecutionContext ctx, List<Value> args) {
    return handleSets(args, SetOp.DIFF);
  }

  private enum SetOp {
    UNION,
    INTERSECT,
    DIFF
  }

  /**
   * Port of {@code handle_sets}: both lists are sorted alphanumerically and merged. Duplicate
   * suppression in the union and intersection compares against the <em>last element written to the
   * output</em> (C's {@code oldp} points into the output buffer), which starts out as the empty
   * string -- so an empty element is dropped from a union once anything else is written, e.g.
   * {@code setunion(,a)} is {@code a}. A separator goes in only once something has been written.
   */
  private static Value handleSets(List<Value> args, SetOp op) {
    char sep = sepArg(args, 2);
    String osep = osepArg(args, 3, String.valueOf(sep));
    List<String> l1 =
        sortList(list2arr(args.get(0).asString(), sep, SET_MAX_ELEMENTS), ListType.ALPHANUM);
    List<String> l2 =
        sortList(list2arr(args.get(1).asString(), sep, SET_MAX_ELEMENTS), ListType.ALPHANUM);
    int n1 = l1.size();
    int n2 = l2.size();
    int i1 = 0;
    int i2 = 0;
    StringBuilder out = new StringBuilder();
    String last = "";

    switch (op) {
      case UNION -> {
        if (n1 == 1 && n2 == 1 && l1.get(0).equals(l2.get(0))) {
          appendSafeStr(out, l1.get(0));
          return Value.of(out.toString());
        }
        while (i1 < n1 && i2 < n2) {
          if (i1 > 0 || i2 > 0) {
            while (i1 < n1 && l1.get(i1).equals(last)) {
              i1++;
            }
            while (i2 < n2 && l2.get(i2).equals(last)) {
              i2++;
            }
          }
          if (i1 < n1 && i2 < n2) {
            if (l1.get(i1).compareTo(l2.get(i2)) < 0) {
              last = writeElement(out, osep, l1.get(i1++));
            } else {
              last = writeElement(out, osep, l2.get(i2++));
            }
          }
        }
        for (; i1 < n1; i1++) {
          if (!last.equals(l1.get(i1))) {
            last = writeElement(out, osep, l1.get(i1));
          }
        }
        for (; i2 < n2; i2++) {
          if (!last.equals(l2.get(i2))) {
            last = writeElement(out, osep, l2.get(i2));
          }
        }
      }
      case INTERSECT -> {
        while (i1 < n1 && i2 < n2) {
          int val = l1.get(i1).compareTo(l2.get(i2));
          if (val == 0) {
            last = writeElement(out, osep, l1.get(i1));
            i1++;
            i2++;
            while (i1 < n1 && l1.get(i1).equals(last)) {
              i1++;
            }
            while (i2 < n2 && l2.get(i2).equals(last)) {
              i2++;
            }
          } else if (val < 0) {
            i1++;
          } else {
            i2++;
          }
        }
      }
      case DIFF -> {
        while (i1 < n1 && i2 < n2) {
          int val = l1.get(i1).compareTo(l2.get(i2));
          if (val == 0) {
            String match = l1.get(i1);
            while (i1 < n1 && l1.get(i1).equals(match)) {
              i1++;
            }
            while (i2 < n2 && l2.get(i2).equals(match)) {
              i2++;
            }
          } else if (val < 0) {
            String item = l1.get(i1);
            writeElement(out, osep, item);
            while (i1 < n1 && l1.get(i1).equals(item)) {
              i1++;
            }
          } else {
            String item = l2.get(i2);
            while (i2 < n2 && l2.get(i2).equals(item)) {
              i2++;
            }
          }
        }
        while (i1 < n1) {
          String item = l1.get(i1);
          writeElement(out, osep, item);
          while (i1 < n1 && l1.get(i1).equals(item)) {
            i1++;
          }
        }
      }
    }
    return Value.of(out.toString());
  }

  /**
   * Appends {@code osep} (if something's already written) and then {@code item}, returning what
   * actually landed for the item -- C's {@code oldp}, which can be a truncated prefix at LBUF.
   */
  private static String writeElement(StringBuilder out, String osep, String item) {
    if (out.length() > 0) {
      appendSafeSep(out, osep);
    }
    int mark = out.length();
    appendSafeStr(out, item);
    return out.substring(mark);
  }

  /** C's {@code get_list_type}, reading the type letter from the 0-based {@code typeIndex}. */
  private static ListType listType(List<Value> args, int typeIndex, List<String> items) {
    if (args.size() > typeIndex) {
      String type = args.get(typeIndex).asString();
      if (type.isEmpty()) {
        return autodetect(items);
      }
      return switch (CLocale.toLower(type.charAt(0))) {
        case 'd' -> ListType.DBREF;
        case 'n' -> ListType.NUMERIC;
        case 'f' -> ListType.FLOAT;
        default -> ListType.ALPHANUM;
      };
    }
    return autodetect(items);
  }

  /**
   * C's {@code autodetect_list}: numeric while every element is a number ({@link
   * CNumbers#isNumber}), float once one contains a {@code '.'}, dbref if the <em>first</em> element
   * is {@code #} plus an integer and all the rest are too, otherwise alphanumeric. Oracle-verified
   * {@code sort(#2 #1 #10)} is {@code #1 #2 #10} and {@code sort(10 9 x)} is alphanumeric {@code 10
   * 9 x}.
   */
  private static ListType autodetect(List<String> items) {
    ListType type = ListType.NUMERIC;
    for (int i = 0; i < items.size(); i++) {
      String item = items.get(i);
      boolean fits =
          switch (type) {
            case NUMERIC -> {
              if (CNumbers.isNumber(item)) {
                if (item.indexOf('.') >= 0) {
                  type = ListType.FLOAT;
                }
                yield true;
              }
              if (i == 0 && isDbrefText(item)) {
                type = ListType.DBREF;
                yield true;
              }
              yield false;
            }
            case FLOAT -> CNumbers.isNumber(item);
            case DBREF -> isDbrefText(item);
            case ALPHANUM -> false;
          };
      if (!fits) {
        return ListType.ALPHANUM;
      }
    }
    return type;
  }

  /** {@code #} followed by an {@code is_integer}. */
  private static boolean isDbrefText(String item) {
    return item.startsWith("#") && CNumbers.isInteger(item, 1, item.length());
  }

  /**
   * C's {@code do_asort}: sorts a copy of {@code items} by the given list type, with keys computed
   * once up front. {@code List.sort} is stable, as glibc's merge-sort {@code qsort} is (see the
   * class javadoc), so elements with equal keys keep their input order.
   */
  static List<String> sortList(List<String> items, ListType type) {
    return switch (type) {
      case ALPHANUM -> {
        List<String> result = new ArrayList<>(items);
        result.sort(null);
        yield result;
      }
      case NUMERIC -> sortByKey(items, CNumbers::atoi);
      case DBREF -> sortByKey(items, SetFunctions::dbnum);
      case FLOAT -> sortByKey(items, s -> CNumbers.atof(s));
    };
  }

  /** C's {@code dbnum}: {@code atoi} of what follows a leading {@code #}, else 0. */
  private static int dbnum(String s) {
    if (s.length() < 2 || s.charAt(0) != '#') {
      return 0;
    }
    return CNumbers.atoi(s, 1, s.length());
  }

  /** An item with its sort key, computed once (a Value per comparison would re-parse it). */
  private record Keyed(double key, String item) {}

  /**
   * {@code items} stably sorted by a numeric {@code key} in {@link #compareFloat}'s order. Integer
   * keys ({@code atoi}, {@code dbnum}) are exact as doubles and compare the same way, so one
   * unboxed helper serves the integer, dbref and float sorts.
   */
  private static List<String> sortByKey(List<String> items, ToDoubleFunction<String> key) {
    List<Keyed> keyed = new ArrayList<>(items.size());
    for (String item : items) {
      keyed.add(new Keyed(key.applyAsDouble(item), item));
    }
    keyed.sort((a, b) -> compareFloat(a.key(), b.key()));
    List<String> result = new ArrayList<>(keyed.size());
    for (Keyed k : keyed) {
      result.add(k.item());
    }
    return result;
  }

  /**
   * Float order by {@code aton()} key, using C's {@code f_comp} {@code <}/{@code >} test (so {@code
   * -0} and {@code 0} are equal, unlike {@link Double#compare}) -- but with NaN sorted last. That's
   * a <b>deliberate divergence</b>: C's {@code f_comp} calls NaN equal to everything, which isn't a
   * valid ordering, so C's output for a list containing NaN is an artifact of its merge order
   * (oracle: {@code sort(nan 2 1 nan 0,f)} is {@code nan 1 2 nan 0}; jmush gives {@code 0 1 2 nan
   * nan}), and {@code List.sort} may throw on an inconsistent comparator.
   */
  private static int compareFloat(double a, double b) {
    if (a < b) {
      return -1;
    }
    if (a > b) {
      return 1;
    }
    return Boolean.compare(Double.isNaN(a), Double.isNaN(b));
  }
}
