package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Hearing;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.Map;

/**
 * {@code look.c}'s looking: {@code look_in} (a location: name, description, success/fail messages,
 * contents, exits), {@code look_simple} (an object), {@code unparse_object} and {@code can_see},
 * with the Pueblo variants. Not yet: {@code indent_desc}, possessive looks ({@code look box's
 * coin}).
 */
public final class Looking {

  // look_in's keys
  static final int SHOW_ATTRIBUTES = 1; // LK_SHOWATTR
  static final int SHOW_EXITS = 2; // LK_SHOWEXIT
  static final int OBEY_TERSE = 4; // LK_OBEYTERSE
  static final int SHOW_VRML = 8; // LK_SHOWVRML
  private static final int INNER_DESC = 16; // LK_IDESC

  /** {@code look_contents}' styles: how a Pueblo link names an item. */
  enum ContentsStyle {
    LOCAL,
    NESTED,
    REMOTE
  }

  private static final String ANSI_HILITE = "\u001b[1m";
  private static final String ANSI_NORMAL = "\u001b[0m";

  private Looking() {
    // static helpers, do not instantiate
  }

  /**
   * {@code unparse_object}: the name, with {@code (#n<flags>)} if {@code player} may examine it
   * ({@code MyopicExam} with {@code obeyMyopic}) or it's CHOWN_OK, JUMP_OK, LINK_OK, DESTROY_OK or
   * ABODE; C's {@code *NOTHING*}, {@code *HOME*}, {@code *VARIABLE*} and {@code *ILLEGAL*} forms.
   */
  public static String unparseObject(
      ExecutionContext ctx, MushObject player, DbRef ref, boolean obeyMyopic) {
    if (ref.equals(DbRef.NOTHING)) {
      return "*NOTHING*";
    }
    if (ref.equals(DbRef.HOME)) {
      return "*HOME*";
    }
    if (ref.equals(DbRef.AMBIGUOUS)) {
      return "*VARIABLE*";
    }
    Database db = ctx.database();
    MushObject target = db.get(ref);
    if (target != null && target.getType() == ObjectType.GARBAGE) {
      return "*GARBAGE*(" + ref + AttributeAccess.flagString(db, player, target) + ")";
    }
    if (!MushObject.isGood(target)) {
      return "*ILLEGAL*(" + ref + ")";
    }
    boolean exam =
        obeyMyopic
            ? AttributeAccess.myopicExam(ctx, player, target)
            : AttributeAccess.examinable(ctx, player, target);
    if (exam
        || target.hasFlag(Flag.CHOWN_OK)
        || target.hasFlag(Flag.JUMP_OK)
        || target.hasFlag(Flag.LINK_OK)
        || target.hasFlag(Flag.DESTROY_OK)
        || target.hasFlag(Flag.ABODE)) {
      return target.getName() + "(" + ref + AttributeAccess.flagString(db, player, target) + ")";
    }
    return target.getName();
  }

  /**
   * {@code can_see}: not sleeping players ({@code dark_sleepers}), not oneself or exits; in a
   * visible location what isn't dark, in a dark one what is LIGHT and not dark -- and one's own
   * dark things ({@code see_own_dark}).
   */
  static boolean canSee(
      ExecutionContext ctx, MushObject player, MushObject thing, boolean canSeeLocation) {
    Database db = ctx.database();
    if (db.config().darkSleepers()
        && thing.getType() == ObjectType.PLAYER
        && !thing.hasFlag(Flag.CONNECTED)
        && !thing.hasFlag(Flag.PUPPET)) {
      return false;
    }
    if (player == thing || thing.getType() == ObjectType.EXIT) {
      return false;
    }
    boolean dark = AttributeAccess.isDark(db, thing);
    boolean visible = canSeeLocation ? !dark : AttributeAccess.isLight(thing) && !dark;
    return visible
        || (db.config().seeOwnedDark() && AttributeAccess.myopicExam(ctx, player, thing));
  }

  /** {@code look_in}: what {@code player} sees of location {@code ref} (only if it hears). */
  static void lookIn(ExecutionContext ctx, MushObject player, DbRef ref, int key) {
    Database db = ctx.database();
    boolean terse = (key & OBEY_TERSE) != 0 && player.hasFlag(Flag.TERSE);
    if (!Hearing.isHearer(ctx, player)) {
      return;
    }
    MushObject loc = db.get(ref);
    if ((key & SHOW_VRML) != 0 && loc != null) {
      showVrmlUrl(ctx, player, loc);
    }
    String name = unparseObject(ctx, player, ref, true);
    if (player.hasFlag(Flag.HTML)) {
      notifyHtml(ctx, player, "<center><h3>");
      Notify.notify(ctx, player, name);
      notifyHtml(ctx, player, "</h3></center>");
    } else {
      Notify.notify(ctx, player, name);
    }
    if (!MushObject.isGood(loc)) {
      return;
    }
    int showKey = 0;
    if (ref.equals(player.getLocation())) {
      showKey |= INNER_DESC;
    }
    if ((key & OBEY_TERSE) != 0) {
      showKey |= OBEY_TERSE;
    }
    showDesc(ctx, player, loc, showKey);
    if (loc.getType() == ObjectType.ROOM) {
      boolean passes = Locks.couldDoit(ctx, player, loc, BuiltinAttributes.LOCK);
      AttributeDefinition pattr = passes ? BuiltinAttributes.SUCC : BuiltinAttributes.FAIL;
      Verbs.perform(
          ctx,
          player,
          loc,
          terse ? null : pattr,
          null,
          passes ? BuiltinAttributes.OSUCC : BuiltinAttributes.OFAIL,
          null,
          passes ? BuiltinAttributes.ASUCC : BuiltinAttributes.AFAIL);
    }
    if ((key & SHOW_ATTRIBUTES) != 0 && !db.config().quietLook() && !terse) {
      lookAttributes(ctx, player, loc);
    }
    if (!terse || db.config().terseShowsContents()) {
      lookContents(ctx, player, loc, "Contents:", ContentsStyle.LOCAL);
    }
    if ((key & SHOW_EXITS) != 0 && (!terse || db.config().terseShowsExits())) {
      lookExits(ctx, player, loc, "Obvious exits:");
    }
  }

  /** {@code look_simple}: an object's name (if examinable), description and attributes. */
  static void lookSimple(
      ExecutionContext ctx, MushObject player, MushObject thing, boolean obeyTerse) {
    if (!Hearing.isHearer(ctx, player)) {
      return;
    }
    if (AttributeAccess.examinable(ctx, player, thing)) {
      Notify.notify(ctx, player, unparseObject(ctx, player, thing.getDbRef(), true));
    }
    if (obeyTerse && player.hasFlag(Flag.TERSE)) {
      Verbs.perform(
          ctx,
          player,
          thing,
          null,
          "You see nothing special.",
          BuiltinAttributes.ODESC,
          null,
          BuiltinAttributes.ADESC);
    } else {
      showADesc(ctx, player, thing, "You see nothing special.");
    }
    Database db = ctx.database();
    if (!db.config().quietLook() && (!player.hasFlag(Flag.TERSE) || db.config().lookObeyTerse())) {
      lookAttributes(ctx, player, thing);
    }
  }

  /** {@code show_desc}: a location's description ({@code Idesc} from inside a non-room). */
  private static void showDesc(ExecutionContext ctx, MushObject player, MushObject loc, int key) {
    if ((key & OBEY_TERSE) != 0 && player.hasFlag(Flag.TERSE)) {
      Verbs.perform(
          ctx, player, loc, null, null, BuiltinAttributes.ODESC, null, BuiltinAttributes.ADESC);
    } else if (loc.getType() != ObjectType.ROOM
        && (key & INNER_DESC) != 0
        && !AttributeAccess.getInherited(ctx.database(), loc, BuiltinAttributes.IDESC)
            .text()
            .isEmpty()) {
      Verbs.perform(
          ctx,
          player,
          loc,
          BuiltinAttributes.IDESC,
          null,
          BuiltinAttributes.ODESC,
          null,
          BuiltinAttributes.ADESC);
    } else {
      showADesc(ctx, player, loc, null);
    }
  }

  /** {@code show_a_desc}: {@code Desc}, or for an HTML player its {@code HTDesc} if set. */
  private static void showADesc(
      ExecutionContext ctx, MushObject player, MushObject loc, String def) {
    AttributeDefinition desc = BuiltinAttributes.DESC;
    if (player.hasFlag(Flag.HTML)
        && !AttributeAccess.getInherited(ctx.database(), loc, BuiltinAttributes.HTDESC)
            .text()
            .isEmpty()) {
      desc = BuiltinAttributes.HTDESC;
    }
    Verbs.perform(
        ctx, player, loc, desc, def, BuiltinAttributes.ODESC, null, BuiltinAttributes.ADESC);
  }

  /**
   * {@code look_contents}: the heading and the things in {@code loc} {@code player} can see; or,
   * with {@code format_contents}, {@code loc}'s {@code ConFormat} instead.
   */
  static void lookContents(
      ExecutionContext ctx,
      MushObject player,
      MushObject loc,
      String heading,
      ContentsStyle style) {
    Database db = ctx.database();
    if (db.config().formatContents()
        && !AttributeAccess.getInherited(db, loc, BuiltinAttributes.LCON_FMT).text().isEmpty()) {
      Verbs.perform(ctx, player, loc, BuiltinAttributes.LCON_FMT, null, null, null, null);
      return;
    }
    boolean canSeeLocation =
        !AttributeAccess.isDark(db, loc)
            || (db.config().seeOwnedDark() && AttributeAccess.examinable(ctx, player, loc));
    boolean any = false;
    for (MushObject thing : Locations.contents(db, loc)) {
      if (canSee(ctx, player, thing, canSeeLocation)) {
        any = true;
        break;
      }
    }
    if (!any) {
      return;
    }
    Notify.notify(ctx, player, heading);
    for (MushObject thing : Locations.contents(db, loc)) {
      if (!canSee(ctx, player, thing, canSeeLocation)) {
        continue;
      }
      String name = unparseObject(ctx, player, thing.getDbRef(), true);
      if (player.hasFlag(Flag.HTML)) {
        String target =
            switch (style) {
              case LOCAL -> pureName(thing);
              case NESTED -> pureName(db.get(thing.getLocation())) + "'s " + pureName(thing);
              case REMOTE -> thing.getDbRef().toString();
            };
        notifyHtml(
            ctx, player, "<a xch_cmd=\"look " + target + "\">" + htmlEscape(name) + "</a>\r\n");
      } else {
        Notify.notify(ctx, player, name);
      }
    }
  }

  /** {@code PureName}: the name without ANSI codes. */
  private static String pureName(MushObject x) {
    return x == null ? "" : Ansi.strip(x.getName());
  }

  /**
   * {@code look_exits}: the heading and the exits of {@code loc} (and its parents) that show --
   * names up to the first {@code ;}, two spaces apart, or for a TRANSPARENT location one "{@code X
   * leads to Y.}" line each; or, with {@code format_exits}, {@code loc}'s {@code ExitFormat}.
   */
  static void lookExits(ExecutionContext ctx, MushObject player, MushObject loc, String heading) {
    Database db = ctx.database();
    if (!MushObject.isGood(loc) || !loc.getType().hasExits()) {
      return;
    }
    if (db.config().formatExits()
        && !AttributeAccess.getInherited(db, loc, BuiltinAttributes.LEXITS_FMT).text().isEmpty()) {
      Verbs.perform(ctx, player, loc, BuiltinAttributes.LEXITS_FMT, null, null, null, null);
      return;
    }
    boolean dark = AttributeAccess.isDark(db, loc);
    int limit = db.config().parentRecursionLimit();
    boolean any = false;
    MushObject parent = loc;
    for (int level = 0; MushObject.isGood(parent) && level < limit && !any; level++) {
      if (parent.getType().hasExits()) {
        for (MushObject exit : Locations.exits(db, parent)) {
          if (exitShows(db, exit, dark)) {
            any = true;
            break;
          }
        }
      }
      parent = db.get(parent.getParent());
    }
    if (!any) {
      return;
    }
    Notify.notify(ctx, player, heading);
    boolean transparent = loc.hasFlag(Flag.TRANSPARENT);
    boolean html = player.hasFlag(Flag.HTML);
    StringBuilder list = new StringBuilder();
    parent = loc;
    for (int level = 0; MushObject.isGood(parent) && level < limit; level++) {
      for (MushObject exit : Locations.exits(db, parent)) {
        if (!exitShows(db, exit, dark)) {
          continue;
        }
        String name = firstName(exit.getName()) + ANSI_NORMAL;
        if (transparent) {
          Notify.notify(ctx, player, name + leadsTo(db, exit.getLocation()));
        } else {
          if (!list.isEmpty()) {
            list.append("  ");
          }
          if (html) {
            list.append("<a xch_cmd=\"")
                .append(Ansi.strip(name))
                .append("\">")
                .append(htmlEscape(name))
                .append("</a>");
          } else {
            list.append(name);
          }
        }
      }
      parent = db.get(parent.getParent());
    }
    if (!transparent) {
      if (html) {
        list.append("\r\n");
        notifyHtml(ctx, player, list.toString());
      } else {
        Notify.notify(ctx, player, list.toString());
      }
    }
  }

  /** A TRANSPARENT location's description of where an exit goes. */
  private static String leadsTo(Database db, DbRef to) {
    if (to.equals(DbRef.NOTHING)) {
      return " leads nowhere.";
    }
    if (to.equals(DbRef.AMBIGUOUS)) {
      return " leads somewhere.";
    }
    if (to.equals(DbRef.HOME)) {
      return " leads home.";
    }
    MushObject destination = db.get(to);
    return MushObject.isGood(destination)
        ? " leads to " + destination.getName() + "."
        : " leads elsewhere.";
  }

  /** An exit shows if it's LIGHT and not dark, or not dark in a location that isn't. */
  private static boolean exitShows(Database db, MushObject exit, boolean darkLocation) {
    boolean dark = AttributeAccess.isDark(db, exit);
    return (AttributeAccess.isLight(exit) && !dark) || (!dark && !darkLocation);
  }

  /** An exit's name up to its first {@code ;}. */
  static String firstName(String name) {
    int semicolon = name.indexOf(';');
    return semicolon < 0 ? name : name.substring(0, semicolon);
  }

  /** {@code html_escape}: {@code <}, {@code >}, {@code &} and {@code "} as entities. */
  private static String htmlEscape(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '&' -> out.append("&amp;");
        case '"' -> out.append("&quot;");
        default -> out.append(c);
      }
    }
    return out.toString();
  }

  /**
   * {@code look_atrs(player, thing, 0, 0)} ({@code quiet_look} off): every attribute of {@code
   * thing} but {@code Desc} and {@code Lock} that {@code player} may read ({@code view_atr}).
   */
  private static void lookAttributes(ExecutionContext ctx, MushObject player, MushObject thing) {
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : thing.getAttributes().entrySet()) {
      AttributeDefinition attribute = entry.getKey();
      if (attribute == BuiltinAttributes.DESC || attribute == BuiltinAttributes.LOCK) {
        continue;
      }
      Resolved value = AttributeAccess.get(thing, attribute);
      if (AttributeAccess.readAttr(ctx, player, thing, attribute, value.owner(), value.flags())) {
        viewAttribute(ctx, player, thing, attribute, value);
      }
    }
  }

  /** {@code view_atr(..., skip_tag 0, is_special 0)}: {@code NAME [#owner flags]: text}. */
  private static void viewAttribute(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      Resolved value) {
    String text = value.text();
    if (attribute.hasFlag(AttributeFlag.IS_LOCK)) {
      text =
          Boolexp.unparseStored(
              ctx.database(), Boolexp.parse(ctx, player, text, true, message -> {}));
    }
    if (!AttributeAccess.controls(ctx, player, thing) && !player.getOwner().equals(value.owner())) {
      Notify.notify(ctx, player, ANSI_HILITE + attribute.name() + ":" + ANSI_NORMAL + " " + text);
      return;
    }
    StringBuilder flags = new StringBuilder();
    appendFlag(flags, value, AttributeFlag.LOCK, '+');
    appendFlag(flags, value, AttributeFlag.NOPROG, '$');
    appendFlag(flags, value, AttributeFlag.HTML, 'H');
    appendFlag(flags, value, AttributeFlag.PRIVATE, 'I');
    appendFlag(flags, value, AttributeFlag.NOPARSE, 'P');
    appendFlag(flags, value, AttributeFlag.REGEXP, 'R');
    appendFlag(flags, value, AttributeFlag.VISUAL, 'V');
    appendFlag(flags, value, AttributeFlag.DARK, 'd');
    appendFlag(flags, value, AttributeFlag.GOD, 'g');
    appendFlag(flags, value, AttributeFlag.MDARK, 'm');
    appendFlag(flags, value, AttributeFlag.WIZARD, 'w');
    String tag;
    if (!value.owner().equals(thing.getOwner()) && !value.owner().equals(DbRef.NOTHING)) {
      tag = attribute.name() + " [" + value.owner() + flags + "]:";
    } else if (!flags.isEmpty()) {
      tag = attribute.name() + " [" + flags + "]:";
    } else {
      tag = attribute.name() + ":";
    }
    Notify.notify(ctx, player, ANSI_HILITE + tag + ANSI_NORMAL + " " + text);
  }

  private static void appendFlag(
      StringBuilder out, Resolved value, AttributeFlag flag, char letter) {
    if (value.flags().contains(flag)) {
      out.append(letter);
    }
  }

  /** {@code show_vrml_url}: for an HTML player, {@code loc}'s VRML_URL graphic, or "hide". */
  static void showVrmlUrl(ExecutionContext ctx, MushObject player, MushObject loc) {
    if (!player.hasFlag(Flag.HTML)) {
      return;
    }
    String url =
        AttributeAccess.getInherited(ctx.database(), loc, BuiltinAttributes.VRML_URL).text();
    notifyHtml(
        ctx,
        player,
        url.isEmpty() ? "<img xch_graph=hide>" : "<img xch_graph=load href=\"" + url + "\">");
  }

  /** {@code notify_html}. */
  static void notifyHtml(ExecutionContext ctx, MushObject player, String message) {
    Notify.notifyCheck(
        ctx,
        player,
        player,
        message,
        Notify.PUP_ALWAYS | Notify.ME_ALL | Notify.F_DOWN | Notify.HTML);
  }
}
