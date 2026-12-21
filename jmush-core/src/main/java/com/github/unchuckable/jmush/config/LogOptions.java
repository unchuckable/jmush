package com.github.unchuckable.jmush.config;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.ModifyBits;
import java.util.List;
import java.util.function.Consumer;

/**
 * {@code log.c}'s {@code logoptions_nametab} (what the {@code log} directive switches: {@code
 * mudconf.log_options}) and {@code logdata_nametab} ({@code log_options}: {@code
 * mudconf.log_info}), with C's bits and defaults. {@code log} switches jmush's log categories
 * ({@code log.LogCategory}); {@code log_options} has no effect (entries carry their subjects as
 * key-values) and is kept for {@code @list logging} and {@code config()}.
 */
public final class LogOptions {

  /** A name table entry: name, {@code minmatch} length, bit. */
  public record Entry(String name, int minLength, int bit) {}

  /** {@code LOG_ALWAYS}: set by default, never by name (its bit reads as negative). */
  public static final int ALWAYS = 0x80000000;

  public static final List<Entry> EVENTS =
      List.of(
          new Entry("accounting", 2, 0x00000002),
          new Entry("all_commands", 2, 0x00000001),
          new Entry("bad_commands", 2, 0x00000004),
          new Entry("buffer_alloc", 3, 0x00004000),
          new Entry("bugs", 3, 0x00000008),
          new Entry("checkpoints", 2, 0x00000010),
          new Entry("config_changes", 2, 0x00000020),
          new Entry("create", 2, 0x00000040),
          new Entry("keyboard_commands", 2, 0x00010000),
          new Entry("killing", 1, 0x00000080),
          new Entry("logins", 1, 0x00000100),
          new Entry("network", 1, 0x00000200),
          new Entry("problems", 1, 0x00008000),
          new Entry("security", 2, 0x00000400),
          new Entry("shouts", 2, 0x00000800),
          new Entry("startup", 2, 0x00001000),
          new Entry("suspect_commands", 2, 0x00020000),
          new Entry("time_usage", 1, 0x00040000),
          new Entry("wizard", 1, 0x00002000));

  public static final List<Entry> DATA =
      List.of(
          new Entry("flags", 1, 0x01),
          new Entry("location", 1, 0x02),
          new Entry("owner", 1, 0x04),
          new Entry("timestamp", 1, 0x08));

  /** {@code cf_init}'s {@code log_options}: always, bugs, security, net, ... time use. */
  public static final int DEFAULT_EVENTS =
      ALWAYS | 0x08 | 0x400 | 0x200 | 0x100 | 0x10 | 0x20 | 0x800 | 0x1000 | 0x2000 | 0x8000 | 0x40
          | 0x40000;

  /** {@code cf_init}'s {@code log_info}: timestamp and location. */
  public static final int DEFAULT_DATA = 0x08 | 0x02;

  private LogOptions() {}

  /** {@code cf_modify_bits} over {@code table}: {@code bits} changed, and C's status. */
  public static ModifyBits.Result modifyBits(
      List<Entry> table, int bits, String value, Consumer<String> tell) {
    return ModifyBits.bits(
        bits,
        value,
        name -> {
          for (Entry entry : table) {
            if (CLocale.minmatch(name, entry.name(), entry.minLength())) {
              return entry.bit();
            }
          }
          return 0;
        },
        tell);
  }
}
