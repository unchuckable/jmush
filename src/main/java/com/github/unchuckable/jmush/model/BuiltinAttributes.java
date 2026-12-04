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
 * constants are named after the C {@code A_*} macros ({@code A_VA + n} as {@code VA}-{@code VZ}),
 * so ported C code reads the same.
 *
 * <p>Display names keep C's mixed case ({@code Desc}, {@code ChownLock}); lookup by name is
 * case-insensitive (see {@link AttributeTable}). The number is the definition's stable {@link
 * AttributeDefinition#id() id}, used only for persistence and import.
 */
public final class BuiltinAttributes {

  /** Number of predefined attributes in the 3.0-p4 table. */
  public static final int COUNT = 159;

  private static final List<AttributeDefinition> ALL_MUTABLE = new ArrayList<>();

  public static final AttributeDefinition OSUCC =
      builtin(1, "Osucc", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OFAIL =
      builtin(2, "Ofail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition FAIL =
      builtin(3, "Fail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition SUCC =
      builtin(4, "Succ", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition PASS =
      builtin(
          5,
          "*Password",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition DESC = builtin(6, "Desc", AttributeFlag.NOPROG);

  public static final AttributeDefinition SEX = builtin(7, "Sex", AttributeFlag.NOPROG);

  public static final AttributeDefinition ODROP =
      builtin(8, "Odrop", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition DROP =
      builtin(9, "Drop", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OKILL = builtin(10, "Okill", AttributeFlag.ODARK);

  public static final AttributeDefinition KILL = builtin(11, "Kill", AttributeFlag.ODARK);

  public static final AttributeDefinition ASUCC = builtin(12, "Asucc", AttributeFlag.ODARK);

  public static final AttributeDefinition AFAIL =
      builtin(13, "Afail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ADROP = builtin(14, "Adrop", AttributeFlag.ODARK);

  public static final AttributeDefinition AKILL = builtin(15, "Akill", AttributeFlag.ODARK);

  public static final AttributeDefinition AUSE = builtin(16, "Ause", AttributeFlag.ODARK);

  public static final AttributeDefinition CHARGES =
      builtin(17, "Charges", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition RUNOUT = builtin(18, "Runout", AttributeFlag.ODARK);

  public static final AttributeDefinition STARTUP = builtin(19, "Startup", AttributeFlag.ODARK);

  public static final AttributeDefinition ACLONE = builtin(20, "Aclone", AttributeFlag.ODARK);

  public static final AttributeDefinition APAY = builtin(21, "Apay", AttributeFlag.ODARK);

  public static final AttributeDefinition OPAY = builtin(22, "Opay", AttributeFlag.ODARK);

  public static final AttributeDefinition PAY = builtin(23, "Pay", AttributeFlag.ODARK);

  public static final AttributeDefinition COST = builtin(24, "Cost", AttributeFlag.ODARK);

  public static final AttributeDefinition MONEY =
      builtin(
          25,
          "*Money",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition LISTEN = builtin(26, "Listen", AttributeFlag.ODARK);

  public static final AttributeDefinition AAHEAR = builtin(27, "Aahear", AttributeFlag.ODARK);

  public static final AttributeDefinition AMHEAR = builtin(28, "Amhear", AttributeFlag.ODARK);

  public static final AttributeDefinition AHEAR = builtin(29, "Ahear", AttributeFlag.ODARK);

  public static final AttributeDefinition LAST =
      builtin(
          30,
          "Last",
          AttributeFlag.WIZARD,
          AttributeFlag.NOCMD,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition QUEUEMAX =
      builtin(31, "QueueMax", AttributeFlag.MDARK, AttributeFlag.WIZARD, AttributeFlag.NOPROG);

  public static final AttributeDefinition IDESC =
      builtin(32, "Idesc", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ENTER = builtin(33, "Enter", AttributeFlag.ODARK);

  public static final AttributeDefinition OXENTER = builtin(34, "Oxenter", AttributeFlag.ODARK);

  public static final AttributeDefinition AENTER = builtin(35, "Aenter", AttributeFlag.ODARK);

  public static final AttributeDefinition ADESC = builtin(36, "Adesc", AttributeFlag.ODARK);

  public static final AttributeDefinition ODESC =
      builtin(37, "Odesc", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition RQUOTA =
      builtin(
          38,
          "Rquota",
          AttributeFlag.MDARK,
          AttributeFlag.NOPROG,
          AttributeFlag.GOD,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition ACONNECT = builtin(39, "Aconnect", AttributeFlag.ODARK);

  public static final AttributeDefinition ADISCONNECT =
      builtin(40, "Adisconnect", AttributeFlag.ODARK);

  public static final AttributeDefinition ALLOWANCE =
      builtin(41, "Allowance", AttributeFlag.MDARK, AttributeFlag.NOPROG, AttributeFlag.WIZARD);

  public static final AttributeDefinition LOCK =
      builtin(
          42,
          "DefaultLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition NAME =
      builtin(
          43,
          "Name",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition COMMENT =
      builtin(44, "Comment", AttributeFlag.MDARK, AttributeFlag.WIZARD);

  public static final AttributeDefinition USE = builtin(45, "Use", AttributeFlag.ODARK);

  public static final AttributeDefinition OUSE = builtin(46, "Ouse", AttributeFlag.ODARK);

  public static final AttributeDefinition SEMAPHORE =
      builtin(
          47,
          "Semaphore",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.WIZARD,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition TIMEOUT =
      builtin(48, "Timeout", AttributeFlag.MDARK, AttributeFlag.NOPROG, AttributeFlag.WIZARD);

  public static final AttributeDefinition QUOTA =
      builtin(
          49,
          "Quota",
          AttributeFlag.MDARK,
          AttributeFlag.NOPROG,
          AttributeFlag.GOD,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition LEAVE = builtin(50, "Leave", AttributeFlag.ODARK);

  public static final AttributeDefinition OLEAVE = builtin(51, "Oleave", AttributeFlag.ODARK);

  public static final AttributeDefinition ALEAVE = builtin(52, "Aleave", AttributeFlag.ODARK);

  public static final AttributeDefinition OENTER = builtin(53, "Oenter", AttributeFlag.ODARK);

  public static final AttributeDefinition OXLEAVE = builtin(54, "Oxleave", AttributeFlag.ODARK);

  public static final AttributeDefinition MOVE = builtin(55, "Move", AttributeFlag.ODARK);

  public static final AttributeDefinition OMOVE = builtin(56, "Omove", AttributeFlag.ODARK);

  public static final AttributeDefinition AMOVE = builtin(57, "Amove", AttributeFlag.ODARK);

  public static final AttributeDefinition ALIAS =
      builtin(
          58,
          "Alias",
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE,
          AttributeFlag.PRIVATE,
          AttributeFlag.CONST);

  public static final AttributeDefinition LENTER =
      builtin(
          59,
          "EnterLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LLEAVE =
      builtin(
          60,
          "LeaveLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LPAGE =
      builtin(
          61,
          "PageLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LUSE =
      builtin(
          62,
          "UseLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LGIVE =
      builtin(
          63,
          "GiveLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition EALIAS =
      builtin(64, "Ealias", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition LALIAS =
      builtin(65, "Lalias", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition EFAIL =
      builtin(66, "Efail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OEFAIL =
      builtin(67, "Oefail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition AEFAIL =
      builtin(68, "Aefail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition LFAIL =
      builtin(69, "Lfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OLFAIL =
      builtin(70, "Olfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ALFAIL =
      builtin(71, "Alfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition REJECT =
      builtin(72, "Reject", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition AWAY =
      builtin(73, "Away", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition IDLE =
      builtin(74, "Idle", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition UFAIL =
      builtin(75, "Ufail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OUFAIL =
      builtin(76, "Oufail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition AUFAIL =
      builtin(77, "Aufail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition TPORT =
      builtin(79, "Tport", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OTPORT =
      builtin(80, "Otport", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OXTPORT =
      builtin(81, "Oxtport", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ATPORT =
      builtin(82, "Atport", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition PRIVS =
      builtin(
          83,
          "*Privileges",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition LOGINDATA =
      builtin(
          84,
          "Logindata",
          AttributeFlag.MDARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.CONST);

  public static final AttributeDefinition LTPORT =
      builtin(
          85,
          "TportLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LDROP =
      builtin(
          86,
          "DropLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LRECEIVE =
      builtin(
          87,
          "ReceiveLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LASTSITE =
      builtin(
          88,
          "Lastsite",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE,
          AttributeFlag.GOD);

  public static final AttributeDefinition INPREFIX =
      builtin(89, "Inprefix", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition PREFIX =
      builtin(90, "Prefix", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition INFILTER =
      builtin(91, "Infilter", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition FILTER =
      builtin(92, "Filter", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition LLINK =
      builtin(
          93,
          "LinkLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LTELOUT =
      builtin(
          94,
          "TeloutLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition FORWARDLIST =
      builtin(95, "Forwardlist", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition MAILFOLDERS =
      builtin(
          96,
          "Mailfolders",
          AttributeFlag.MDARK,
          AttributeFlag.WIZARD,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition LUSER =
      builtin(
          97,
          "UserLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LPARENT =
      builtin(
          98,
          "ParentLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition LCONTROL =
      builtin(
          99,
          "ControlLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition VA = builtin(100, "VA", AttributeFlag.ODARK);

  public static final AttributeDefinition VB = builtin(101, "VB", AttributeFlag.ODARK);

  public static final AttributeDefinition VC = builtin(102, "VC", AttributeFlag.ODARK);

  public static final AttributeDefinition VD = builtin(103, "VD", AttributeFlag.ODARK);

  public static final AttributeDefinition VE = builtin(104, "VE", AttributeFlag.ODARK);

  public static final AttributeDefinition VF = builtin(105, "VF", AttributeFlag.ODARK);

  public static final AttributeDefinition VG = builtin(106, "VG", AttributeFlag.ODARK);

  public static final AttributeDefinition VH = builtin(107, "VH", AttributeFlag.ODARK);

  public static final AttributeDefinition VI = builtin(108, "VI", AttributeFlag.ODARK);

  public static final AttributeDefinition VJ = builtin(109, "VJ", AttributeFlag.ODARK);

  public static final AttributeDefinition VK = builtin(110, "VK", AttributeFlag.ODARK);

  public static final AttributeDefinition VL = builtin(111, "VL", AttributeFlag.ODARK);

  public static final AttributeDefinition VM = builtin(112, "VM", AttributeFlag.ODARK);

  public static final AttributeDefinition VN = builtin(113, "VN", AttributeFlag.ODARK);

  public static final AttributeDefinition VO = builtin(114, "VO", AttributeFlag.ODARK);

  public static final AttributeDefinition VP = builtin(115, "VP", AttributeFlag.ODARK);

  public static final AttributeDefinition VQ = builtin(116, "VQ", AttributeFlag.ODARK);

  public static final AttributeDefinition VR = builtin(117, "VR", AttributeFlag.ODARK);

  public static final AttributeDefinition VS = builtin(118, "VS", AttributeFlag.ODARK);

  public static final AttributeDefinition VT = builtin(119, "VT", AttributeFlag.ODARK);

  public static final AttributeDefinition VU = builtin(120, "VU", AttributeFlag.ODARK);

  public static final AttributeDefinition VV = builtin(121, "VV", AttributeFlag.ODARK);

  public static final AttributeDefinition VW = builtin(122, "VW", AttributeFlag.ODARK);

  public static final AttributeDefinition VX = builtin(123, "VX", AttributeFlag.ODARK);

  public static final AttributeDefinition VY = builtin(124, "VY", AttributeFlag.ODARK);

  public static final AttributeDefinition VZ = builtin(125, "VZ", AttributeFlag.ODARK);

  public static final AttributeDefinition GFAIL =
      builtin(129, "Gfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OGFAIL =
      builtin(130, "Ogfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition AGFAIL =
      builtin(131, "Agfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition RFAIL =
      builtin(132, "Rfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ORFAIL =
      builtin(133, "Orfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ARFAIL =
      builtin(134, "Arfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition DFAIL =
      builtin(135, "Dfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ODFAIL =
      builtin(136, "Odfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ADFAIL =
      builtin(137, "Adfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition TFAIL =
      builtin(138, "Tfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OTFAIL =
      builtin(139, "Otfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ATFAIL =
      builtin(140, "Atfail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition TOFAIL =
      builtin(141, "Tofail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition OTOFAIL =
      builtin(142, "Otofail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition ATOFAIL =
      builtin(143, "Atofail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition LASTPAGE =
      builtin(
          200,
          "Lastpage",
          AttributeFlag.INTERNAL,
          AttributeFlag.NOCMD,
          AttributeFlag.NOPROG,
          AttributeFlag.GOD,
          AttributeFlag.PRIVATE);

  public static final AttributeDefinition MAIL =
      builtin(201, "Mailsucc", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition AMAIL =
      builtin(202, "Amail", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition SIGNATURE =
      builtin(203, "Signature", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition DAILY = builtin(204, "Daily", AttributeFlag.ODARK);

  public static final AttributeDefinition MAILTO =
      builtin(
          205,
          "Mailto",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition MAILMSG =
      builtin(
          206,
          "Mailmsg",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition MAILSUB =
      builtin(
          207,
          "Mailsub",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition MAILCURF =
      builtin(
          208,
          "Mailcurf",
          AttributeFlag.MDARK,
          AttributeFlag.WIZARD,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition LSPEECH =
      builtin(
          209,
          "SpeechLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition PROGCMD =
      builtin(
          210,
          "ProgCmd",
          AttributeFlag.DARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.INTERNAL);

  public static final AttributeDefinition MAILFLAGS =
      builtin(
          211,
          "Mailflags",
          AttributeFlag.MDARK,
          AttributeFlag.WIZARD,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition DESTROYER =
      builtin(212, "Destroyer", AttributeFlag.MDARK, AttributeFlag.WIZARD, AttributeFlag.NOPROG);

  public static final AttributeDefinition NEWOBJS =
      builtin(
          213,
          "NewObjs",
          AttributeFlag.MDARK,
          AttributeFlag.NOPROG,
          AttributeFlag.GOD,
          AttributeFlag.NOCMD,
          AttributeFlag.NOCLONE);

  public static final AttributeDefinition LCON_FMT =
      builtin(214, "ConFormat", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition LEXITS_FMT =
      builtin(215, "ExitFormat", AttributeFlag.ODARK, AttributeFlag.NOPROG);

  public static final AttributeDefinition EXITVARDEST = builtin(216, "ExitTo", AttributeFlag.ODARK);

  public static final AttributeDefinition LCHOWN =
      builtin(
          217,
          "ChownLock",
          AttributeFlag.ODARK,
          AttributeFlag.NOPROG,
          AttributeFlag.NOCMD,
          AttributeFlag.IS_LOCK);

  public static final AttributeDefinition VRML_URL = builtin(220, "VRML_URL", AttributeFlag.ODARK);

  public static final AttributeDefinition HTDESC = builtin(221, "HTDesc", AttributeFlag.NOPROG);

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
