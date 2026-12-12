package com.github.unchuckable.jmush.model;

/**
 * {@code predicates.c}'s money: who pays ({@code payfor}, {@code giveto}: an object's owner;
 * wizards, the immortal and {@code FREE_MONEY} holders never), {@code payfees} (money and {@link
 * Quotas}) and {@code OBJECT_ENDOWMENT}.
 */
public final class Money {

  private Money() {
    // static helpers, do not instantiate
  }

  /** Whether {@code who}'s money never changes: it or its owner is a wizard, immortal or free. */
  public static boolean isFree(Database db, MushObject who) {
    return free(db, who) || free(db, db.get(who.getOwner()));
  }

  private static boolean free(Database db, MushObject x) {
    return x != null
        && (AttributeAccess.isWizard(db, x)
            || x.hasPower(Power.FREE_MONEY)
            || x.hasFlag(Flag.IMMORTAL));
  }

  /**
   * {@code canpayfees}' money part: {@code who} or its owner is a wizard or has FREE_MONEY, or the
   * owner has {@code cost}. Unlike {@link #payFor}, C doesn't let IMMORTAL off here.
   */
  public static boolean canPay(Database db, MushObject who, int cost) {
    MushObject owner = db.get(who.getOwner());
    if (freeToPay(db, who) || freeToPay(db, owner)) {
      return true;
    }
    return owner != null && owner.getPennies() >= cost;
  }

  private static boolean freeToPay(Database db, MushObject x) {
    return x != null && (AttributeAccess.isWizard(db, x) || x.hasPower(Power.FREE_MONEY));
  }

  /**
   * {@code OBJECT_DEPOSIT(pennies)}: what a thing worth {@code pennies} cost to make, refunded when
   * it is destroyed or given away by {@code @chown}.
   */
  public static int deposit(Database db, int pennies) {
    return (pennies - db.config().sacrificeAdjust()) * db.config().sacrificeFactor();
  }

  /**
   * {@code payfor}: {@code who}'s owner pays {@code cost} if it can; whether it did (or is free).
   */
  public static boolean payFor(Database db, MushObject who, int cost) {
    if (isFree(db, who)) {
      return true;
    }
    MushObject owner = db.get(who.getOwner());
    if (owner == null || owner.getPennies() < cost) {
      return false;
    }
    owner.setPennies(owner.getPennies() - cost);
    return true;
  }

  /**
   * {@code payfees(who, pennies, quota, objtype)}: with {@code quotas} on, {@code who}'s owner uses
   * up {@code quota} of its {@code type}'s quota; then {@link #payFor} {@code pennies}. Negative
   * amounts refund. Check first ({@code canpayfees}): this charges regardless.
   */
  public static boolean payFees(
      Database db, MushObject who, int pennies, int quota, ObjectType type) {
    if (db.config().quotas()) {
      Quotas.pay(db, who, quota, type);
    }
    return payFor(db, who, pennies);
  }

  /** {@code giveto}: {@code who}'s owner gets {@code pennies}, unless free. */
  public static void giveTo(Database db, MushObject who, int pennies) {
    if (isFree(db, who)) {
      return;
    }
    MushObject owner = db.get(who.getOwner());
    if (owner != null) {
      owner.setPennies(owner.getPennies() + pennies);
    }
  }

  /** {@code OBJECT_ENDOWMENT(cost)}: a new thing's value. */
  public static int endowment(Database db, int cost) {
    return cost / db.config().sacrificeFactor() + db.config().sacrificeAdjust();
  }
}
