package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.List;
import org.slf4j.event.Level;

/**
 * {@code wiz.c}'s administration commands: {@code @enable}/{@code @disable}, {@code @boot}, {@code
 * @toad}, {@code @newpassword}, {@code @readcache}, {@code @poor}, {@code @cut}, {@code @motd} and
 * {@code @listmotd}
 * ({@code @teleport} and {@code @force} are in {@link MoveCommands} and {@link ControlCommands}).
 */
final class WizardCommands {

  private static final int GLOB_ENABLE = 1;
  private static final int GLOB_DISABLE = 2;

  private WizardCommands() {
    // static helpers, do not instantiate
  }

  /** {@code do_global}: switches one of the global control flags ({@link ControlFlag}). */
  @MushCommand(
      name = "@enable",
      perms = CommandAccess.WIZARD,
      key = GLOB_ENABLE,
      callSequence = CallSequence.ONE_ARG)
  @MushCommand(
      name = "@disable",
      perms = CommandAccess.WIZARD,
      key = GLOB_DISABLE,
      callSequence = CallSequence.ONE_ARG)
  private static void global(
      ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    ControlFlag flag = ControlFlag.find(name);
    if (flag == null) {
      Notify.notifyQuiet(ctx, player, "I don't know about that flag.");
      return;
    }
    boolean enable = key == GLOB_ENABLE;
    db.setEnabled(flag, enable);
    GameLog.at(db.config(), LogCategory.CONFIG_CHANGES)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("flag", flag.name().toLowerCase(java.util.Locale.ROOT))
        .addKeyValue("enabled", enable)
        .log("control flag");
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, enable ? "Enabled." : "Disabled.");
    }
  }

  private static final int BOOT_QUIET = 1;
  private static final int BOOT_PORT = 2;
  private static final int TOAD_NO_CHOWN = 1;
  private static final int MOTD_ALL = 0;
  private static final int MOTD_WIZ = 1;
  private static final int MOTD_DOWN = 2;
  private static final int MOTD_FULL = 4;
  private static final int MOTD_LIST = 8;
  private static final int MOTD_BRIEF = 16;

  /**
   * {@code init_match(player, name, TYPE_PLAYER); match_neighbor(); match_absolute();
   * match_player(); noisy_match_result()}.
   */
  static MushObject matchPlayerNoisy(ExecutionContext ctx, String name) {
    MushObject player = ctx.getExecutor();
    ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.PLAYER);
    md.matchNeighbor();
    md.matchAbsolute();
    md.matchPlayer();
    MushObject found = md.result();
    if (found == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    return found;
  }

  private static String connections(int count) {
    return count + " connection" + (count == 1 ? "" : "s") + " closed.";
  }

  /**
   * {@code do_boot}: disconnects a player (every connection) or, with {@code /port}, one connection
   * by its descriptor number, telling them who showed them the door unless {@code /quiet}. Needs
   * the BOOT power or a wizard; God can't be booted, and only God boots non-players.
   */
  @MushCommand(
      name = "@boot",
      perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "port",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = BOOT_PORT,
            multiple = true),
        @CommandSwitch(
            name = "quiet",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = BOOT_QUIET,
            multiple = true)
      })
  private static void boot(
      ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    if (!player.hasPower(Power.BOOT) && !AttributeAccess.isWizard(db, player)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    MushObject victim = null;
    int port = 0;
    if ((key & BOOT_PORT) != 0) {
      if (!CNumbers.isNumber(name, 0, name.length())) {
        Notify.notifyQuiet(ctx, player, "That's not a number!");
        return;
      }
      port = CNumbers.atoi(name);
    } else {
      victim = matchPlayerNoisy(ctx, name);
      if (victim == null) {
        return;
      }
      if (AttributeAccess.isGod(victim)) {
        Notify.notifyQuiet(ctx, player, "You cannot boot that player!");
        return;
      }
      if ((victim.getType() != ObjectType.PLAYER && !AttributeAccess.isGod(player))
          || player == victim) {
        Notify.notifyQuiet(ctx, player, "You can only boot off other players!");
        return;
      }
      Notify.notifyQuiet(ctx, player, "You booted " + victim.getName() + " off!");
    }
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("target", victim == null ? "port " + port : GameLog.object(victim))
        .log("boot");
    String message =
        (key & BOOT_QUIET) != 0 ? null : Lbuf.cap(player.getName() + " gently shows you the door.");
    int count =
        (key & BOOT_PORT) != 0
            ? db.connections().bootPort(port, !AttributeAccess.isGod(player), message)
            : db.connections().boot(victim, message);
    Notify.notifyQuiet(ctx, player, connections(count));
  }

  /**
   * {@code do_toad}: turns a player into a HALTED thing named "a slimy toad named ...", with one
   * penny, its possessions (and itself) given to the new owner (the toader by default) unless
   * {@code /no_chown}, and its connections closed. Not players with No_Destroy.
   */
  @MushCommand(
      name = "@toad",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches =
          @CommandSwitch(
              name = "no_chown",
              minLength = 1,
              perms = CommandAccess.WIZARD,
              key = TOAD_NO_CHOWN,
              multiple = true))
  private static void toad(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String toadName,
      String newOwner) {
    MushObject victim = matchPlayerNoisy(ctx, toadName);
    if (victim == null) {
      return;
    }
    if (victim.getType() != ObjectType.PLAYER) {
      Notify.notifyQuiet(ctx, player, "Try @destroy instead.");
      return;
    }
    if (victim.hasPower(Power.NO_DESTROY) || AttributeAccess.isWizard(db, victim)) {
      Notify.notifyQuiet(ctx, player, "You can't toad that player.");
      return;
    }
    MushObject recipient = player;
    if (newOwner != null && !newOwner.isEmpty()) {
      recipient = matchPlayerNoisy(ctx, newOwner);
      if (recipient == null) {
        return;
      }
    }
    int count;
    if ((key & TOAD_NO_CHOWN) != 0) {
      count = -1;
    } else {
      count = ChownCommands.chownAll(db, victim, recipient, player, 0);
      victim.setOwner(recipient.getDbRef());
    }
    // s_Flags(victim, TYPE_THING | HALT); flag words two and three cleared
    for (Flag flag : List.copyOf(victim.getFlags())) {
      victim.removeFlag(flag);
    }
    victim.setType(ObjectType.THING);
    victim.addFlag(Flag.HALTED);
    victim.setPennies(1);
    String name = victim.getName();
    Notify.notifyExcept2(
        ctx,
        db.get(victim.getLocation()),
        player,
        victim,
        player,
        name + " has been turned into a slimy toad!");
    Notify.notifyQuiet(
        ctx, player, "You toaded " + name + "! (" + (count + 1) + " objects @chowned)");
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("victim", GameLog.object(victim))
        .log("toad");
    victim.setName("a slimy toad named " + name);
    int closed = db.connections().boot(victim, "You have been turned into a slimy toad!");
    Notify.notifyQuiet(ctx, player, connections(closed));
  }

  /**
   * {@code do_newpassword}: sets a player's password (an empty one too, but no bad one), telling
   * them who did; never God's.
   */
  @MushCommand(
      name = "@newpassword",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.TWO_ARG)
  private static void newPassword(
      ExecutionContext ctx, MushObject player, Database db, String name, String password) {
    MushObject victim = ObjectMatching.lookupPlayer(db, player, name, false);
    if (victim == null) {
      Notify.notifyQuiet(ctx, player, "No such player.");
      return;
    }
    if (!password.isEmpty()) {
      String problem = ObjectNames.passwordProblem(password, db.config().saferPasswords());
      if (problem != null) {
        Notify.notify(ctx, player, problem);
        return;
      }
    }
    if (AttributeAccess.isGod(victim)) {
      Notify.notifyQuiet(ctx, player, "You cannot change that player's password.");
      return;
    }
    Players.setPassword(victim, password);
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("victim", GameLog.object(victim))
        .log("new password");
    Notify.notifyQuiet(ctx, player, "Password changed.");
    Notify.notifyQuiet(
        ctx, victim, Lbuf.cap("Your password has been changed by " + player.getName() + "."));
  }

  /**
   * {@code do_readcache}: the help files ({@code helpindex_load}) and the text files ({@code
   * fcache_load}, through the server) read again, each reported unless the player is QUIET.
   */
  @MushCommand(name = "@readcache", perms = CommandAccess.WIZARD)
  private static void readcache(ExecutionContext ctx, MushObject player, Database db) {
    HelpFiles help = HelpFiles.of(db);
    HelpFiles reloaded = help.reload();
    if (reloaded != help) {
      reloaded.attach(db);
      reloaded
          .problems()
          .forEach(
              problem ->
                  GameLog.at(db.config(), LogCategory.PROBLEMS, Level.WARN)
                      .addKeyValue("problem", problem)
                      .log("help file"));
    }
    boolean quiet = player.hasFlag(Flag.QUIET);
    if (!quiet) {
      Notify.notify(ctx, player, "Indexed file cache updated.");
    }
    String sizes = db.connections().reloadTextFiles();
    if (sizes != null && !quiet) {
      Notify.notify(ctx, player, sizes);
    }
  }

  /** {@code do_poor}: no player keeps more pennies than the number given. */
  @MushCommand(
      name = "@poor",
      perms = CommandAccess.GOD,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void poor(Database db, String amount) {
    if (!CNumbers.isNumber(amount, 0, amount.length())) {
      return;
    }
    int max = CNumbers.atoi(amount);
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && x.getType() == ObjectType.PLAYER && max < x.getPennies()) {
        x.setPennies(max);
      }
    }
  }

  /**
   * {@code do_cut}: cuts the list an object is in after it ({@code s_Next(object, NOTHING)}) --
   * what follows is lost to the list, for {@code @dbck} to find.
   */
  @MushCommand(
      name = "@cut",
      perms = CommandAccess.WIZARD | CommandAccess.LOCATION,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void cut(ExecutionContext ctx, MushObject player, String thing) {
    MushObject object = Matching.matchControlled(ctx, thing);
    if (object == null) {
      // match_controlled already complained; C's switch sees NOTHING (an ambiguous match too)
      Notify.notifyQuiet(ctx, player, "No match.");
      return;
    }
    object.setNext(DbRef.NOTHING);
    Notify.notifyQuiet(ctx, player, "Cut.");
  }

  /**
   * {@code do_motd}: sets the connect ({@code /connect}, the default), wizard, down or full
   * message, or lists them ({@code /list}, {@code @listmotd}; wizards see all four, with the motd
   * files first unless {@code /brief}).
   */
  @MushCommand(
      name = "@motd",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.ONE_ARG,
      switches = {
        @CommandSwitch(
            name = "brief",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = MOTD_BRIEF,
            multiple = true),
        @CommandSwitch(
            name = "connect",
            minLength = 1,
            perms = CommandAccess.WIZARD,
            key = MOTD_ALL),
        @CommandSwitch(name = "down", minLength = 1, perms = CommandAccess.WIZARD, key = MOTD_DOWN),
        @CommandSwitch(name = "full", minLength = 1, perms = CommandAccess.WIZARD, key = MOTD_FULL),
        @CommandSwitch(name = "list", minLength = 1, key = MOTD_LIST),
        @CommandSwitch(name = "wizard", minLength = 1, perms = CommandAccess.WIZARD, key = MOTD_WIZ)
      })
  @MushCommand(
      name = "@listmotd",
      key = MOTD_LIST,
      callSequence = CallSequence.ONE_ARG,
      switches =
          @CommandSwitch(
              name = "brief",
              minLength = 1,
              perms = CommandAccess.WIZARD,
              key = MOTD_BRIEF))
  private static void motd(
      ExecutionContext ctx, MushObject player, Database db, int key, String message) {
    boolean brief = false;
    if ((key & MOTD_BRIEF) != 0) {
      brief = true;
      key &= ~MOTD_BRIEF;
      if (key == MOTD_ALL) {
        key = MOTD_LIST;
      } else if (key != MOTD_LIST) {
        key |= MOTD_BRIEF;
      }
    }
    MushConfig config = db.config();
    switch (key) {
      case MOTD_ALL -> setMotd(ctx, player, config, MushConfig.MotdKind.CONNECT, message, "MOTD");
      case MOTD_WIZ ->
          setMotd(ctx, player, config, MushConfig.MotdKind.WIZARD, message, "Wizard MOTD");
      case MOTD_DOWN ->
          setMotd(ctx, player, config, MushConfig.MotdKind.DOWN, message, "Down MOTD");
      case MOTD_FULL ->
          setMotd(ctx, player, config, MushConfig.MotdKind.FULL, message, "Full MOTD");
      case MOTD_LIST -> {
        if (AttributeAccess.isWizard(db, player)) {
          if (!brief) {
            Notify.notifyQuiet(ctx, player, "----- motd file -----");
            db.connections().sendFile(player, Connections.TextFile.MOTD);
            Notify.notifyQuiet(ctx, player, "----- wizmotd file -----");
            db.connections().sendFile(player, Connections.TextFile.WIZMOTD);
            Notify.notifyQuiet(ctx, player, "----- motd messages -----");
          }
          Notify.notifyQuiet(ctx, player, "MOTD: " + config.motdMessage());
          Notify.notifyQuiet(ctx, player, "Wizard MOTD: " + config.wizardMotdMessage());
          Notify.notifyQuiet(ctx, player, "Down MOTD: " + config.downMotdMessage());
          Notify.notifyQuiet(ctx, player, "Full MOTD: " + config.fullMotdMessage());
        } else {
          // do_motd: a guest gets the guest file instead
          db.connections()
              .sendFile(
                  player,
                  player.hasPower(Power.GUEST)
                      ? Connections.TextFile.GUEST
                      : Connections.TextFile.MOTD);
          Notify.notifyQuiet(ctx, player, config.motdMessage());
        }
      }
      default -> Notify.notifyQuiet(ctx, player, "Illegal combination of switches.");
    }
  }

  private static void setMotd(
      ExecutionContext ctx,
      MushObject player,
      MushConfig config,
      MushConfig.MotdKind kind,
      String message,
      String label) {
    config.setMotd(kind, message);
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Set: " + label + ".");
    }
  }
}
