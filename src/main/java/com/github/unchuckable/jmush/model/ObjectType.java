package com.github.unchuckable.jmush.model;

/**
 * An object's type ({@code flags.h}'s {@code TYPE_*}). {@link #isGood()} is C's {@code Good_obj}
 * type test ({@code Typeof(x) < GOODTYPE}): everything but {@link #GARBAGE}.
 */
public enum ObjectType {
  ROOM,
  THING,
  EXIT,
  PLAYER,
  ZONE,
  GARBAGE;

  public boolean isGood() {
    return this != GARBAGE;
  }
}
