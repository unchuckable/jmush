package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The game's help files ({@code mudstate.hfiletab} and its indexes), by the number the config's
 * {@link MushConfig#helpFiles()} gives them, kept on the {@link Database} ({@link #attach}).
 * Without any (tests), every file is {@link HelpFile#EMPTY}.
 */
public final class HelpFiles {

  private static final HelpFiles NONE = new HelpFiles(List.of(), List.of());

  private final List<HelpFile> files;
  private final List<String> problems;

  private HelpFiles(List<HelpFile> files, List<String> problems) {
    this.files = List.copyOf(files);
    this.problems = List.copyOf(problems);
  }

  /**
   * Reads and indexes each help file's {@code <path>.txt} relative to {@code gameDirectory}. A file
   * that can't be read has no topics (C logs it), and is listed in {@link #problems()}.
   */
  public static HelpFiles load(MushConfig config, Path gameDirectory) {
    List<HelpFile> files = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (MushConfig.HelpFileLine line : config.helpFiles()) {
      Path path = gameDirectory.resolve(line.path() + ".txt");
      try {
        files.add(HelpFile.of(Files.readAllBytes(path)));
      } catch (IOException e) {
        files.add(HelpFile.EMPTY);
        problems.add("can't read " + path + " for " + line.command());
      }
    }
    return new HelpFiles(files, problems);
  }

  /** The help files {@code db} has, or none. */
  public static HelpFiles of(Database db) {
    HelpFiles files = db.extension(HelpFiles.class);
    return files == null ? NONE : files;
  }

  /** Makes these {@code db}'s help files. */
  public void attach(Database db) {
    db.setExtension(HelpFiles.class, this);
  }

  /** Help file {@code number}, or {@link HelpFile#EMPTY}. */
  public HelpFile file(int number) {
    return number >= 0 && number < files.size() ? files.get(number) : HelpFile.EMPTY;
  }

  /** The files {@link #load} couldn't read. */
  public List<String> problems() {
    return problems;
  }
}
