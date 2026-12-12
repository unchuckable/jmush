package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.DefaultFlags;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@code mguests.c}: guest characters, made from the prototype {@code guest_char_num} when someone
 * connects as a name starting with {@code guest_prefix}, named {@code <prefix>1} to {@code
 * <prefix><number_guests>}, and destroyed by {@code guest_nuker} once disconnected -- at the next
 * guest's login, as C does.
 */
public final class Guests {

  private Guests() {}

  /**
   * Whether connecting as {@code user} makes a guest: it starts with {@code guest_prefix}, ignoring
   * case ({@code string_prefix}), and a prototype is configured. A prototype that isn't a good
   * object counts as none (C would read garbage).
   */
  public static boolean wanted(Database db, String user) {
    MushConfig config = db.config();
    return config.guestCharNum() != DbRef.NOTHING.number()
        && MushObject.isGood(db.get(config.guestCharNum()))
        && NameMatching.stringPrefix(db.text(), user, 0, config.guestPrefix());
  }

  /**
   * {@code make_guest}: destroys the disconnected guests, then creates the first free one; its
   * name, or null after telling {@code connection} why not.
   */
  public static String make(CommandProcessor processor, Consumer<String> connection) {
    Database db = processor.database();
    MushConfig config = db.config();
    MushObject nuker = nuker(db);
    ExecutionContext ctx = processor.context(nuker);
    int count = config.numberGuests();
    for (int i = 0; i < count; i++) {
      MushObject guest = ObjectMatching.lookupPlayer(db, null, name(config, i), false);
      if (guest != null && !guest.hasFlag(Flag.CONNECTED)) {
        destroy(ctx, nuker, guest);
      }
    }
    int free = 0;
    while (free < count
        && ObjectMatching.lookupPlayer(db, null, name(config, free), false) != null) {
      free++;
    }
    if (free == count) {
      connection.accept("GAME: All guest ID's are busy, please try again later.\n");
      return null;
    }
    MushObject guest = create(processor, nuker, name(config, free));
    if (guest == null) {
      connection.accept("GAME: Error creating guest ID, please try again later.\n");
      return null;
    }
    return guest.getName();
  }

  private static String name(MushConfig config, int i) {
    return config.guestPrefix() + (i + 1);
  }

  /** {@code guest_nuker}, or God if that isn't a good wizard (C resets it so). */
  private static MushObject nuker(Database db) {
    MushObject nuker = db.get(db.config().guestNuker());
    if (!MushObject.isGood(nuker) || !AttributeAccess.isWizard(db, nuker)) {
      nuker = db.get(Database.GOD);
    }
    return nuker;
  }

  /** {@code destroy_guest}: a GUEST player is destroyed as if by the nuker. */
  private static void destroy(ExecutionContext ctx, MushObject nuker, MushObject guest) {
    if (!guest.hasPower(Power.GUEST)) {
      return;
    }
    guest.setAttribute(BuiltinAttributes.DESTROYER, Integer.toString(nuker.getDbRef().number()));
    Destruction.destroyPlayer(ctx, guest);
  }

  /**
   * {@code create_guest}: a player with the GUEST power, its password the prefix, placed in {@code
   * guest_starting_room} (else the starting room), with the prototype's flags (less {@code
   * stripped_flags}), pennies, zone, parent and attributes, locked to itself.
   */
  private static MushObject create(CommandProcessor processor, MushObject nuker, String name) {
    Database db = processor.database();
    MushConfig config = db.config();
    MushObject prototype = db.get(config.guestCharNum());
    ExecutionContext ctx = processor.context(nuker);
    // create_player(name, prefix, guest_nuker, 0, 1): the nuker is the creator, paying the quota
    MushObject player =
        Players.create(
            db,
            name,
            config.guestPrefix(),
            true,
            null,
            () -> {
              int quota = config.startingQuota();
              if (!ChownCommands.canPayFees(ctx, nuker, nuker, 0, quota, ObjectType.PLAYER)) {
                return false;
              }
              Money.payFees(db, nuker, 0, quota, ObjectType.PLAYER);
              return true;
            },
            message -> {});
    if (player == null) {
      return null;
    }
    Modules.of(db).playerCreated(processor.context(player), player, true);
    player.addPower(Power.GUEST);
    MushObject start = db.get(config.guestStartingRoom());
    Locations.move(db, player, MushObject.isGood(start) ? start.getDbRef() : Players.startRoom(db));
    Set<Flag> flags = EnumSet.noneOf(Flag.class);
    flags.addAll(prototype.getFlags());
    flags.removeAll(db.defaultFlags(DefaultFlags.STRIPPED));
    player.setFlags(flags);
    player.setPennies(prototype.getPennies());
    player.setZone(prototype.getZone());
    player.setParent(prototype.getParent());
    // do_lock(player, player, A_LOCK / A_LENTER, "#<player>", "me")
    String self = Boolexp.unparseStored(db, new Boolexp.Const(player.getDbRef()));
    player.setAttribute(BuiltinAttributes.LOCK, AttributeValue.of(self));
    player.setAttribute(BuiltinAttributes.LENTER, AttributeValue.of(self));
    BuildCommands.copyAttributes(ctx, player, prototype);
    return player;
  }
}
