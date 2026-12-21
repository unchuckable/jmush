package com.github.unchuckable.jmush.mushcode.functions;

import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Function;

/**
 * What annotation-scanned provider classes share -- {@code @MushFunction}'s function providers and
 * {@code @MushCommand}'s command providers: the static-provider convention (a {@code final} class
 * with only private constructors), a lookup in the provider's own class, and adapters from its
 * static methods onto a functional interface.
 */
public final class ProviderSupport {

  /**
   * Whether adapters call their method through a {@code MethodHandle} from an ordinary lambda
   * instead of a class spun by {@code LambdaMetafactory}: in a GraalVM native image, which can't
   * define classes at runtime (it sets {@code org.graalvm.nativeimage.imagecode}), or when {@code
   * jmush.directAdapters} is {@code true} (to try that path on the JVM, and to let the native-image
   * agent record what it needs).
   */
  static final boolean DIRECT_ADAPTERS =
      System.getProperty("org.graalvm.nativeimage.imagecode") != null
          || Boolean.getBoolean("jmush.directAdapters");

  private ProviderSupport() {
    // static helpers, do not instantiate
  }

  /**
   * Checks the static-provider convention.
   *
   * @param annotation the annotation's name for the message, e.g. {@code "@MushFunction"}
   * @throws IllegalArgumentException if {@code providerClass} isn't {@code final} or has a
   *     constructor that isn't private
   */
  public static void checkConvention(Class<?> providerClass, String annotation) {
    if (!Modifier.isFinal(providerClass.getModifiers())) {
      throw new IllegalArgumentException(
          annotation + " provider class must be final: " + providerClass.getName());
    }
    for (Constructor<?> constructor : providerClass.getDeclaredConstructors()) {
      if (!Modifier.isPrivate(constructor.getModifiers())) {
        throw new IllegalArgumentException(
            annotation
                + " provider class must have only private constructors: "
                + providerClass.getName());
      }
    }
  }

  /**
   * A lookup in the provider's own class, so the adapters are defined in its class loader: a
   * module's provider isn't visible from jmush's loader.
   */
  public static MethodHandles.Lookup lookup(Class<?> providerClass) {
    try {
      return MethodHandles.privateLookupIn(providerClass, MethodHandles.lookup());
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("no access to provider " + providerClass, e);
    }
  }

  /**
   * Builds a {@code LambdaMetafactory} adapter from the static {@code method} onto the given
   * single-abstract-method interface -- the same class-spinning mechanism {@code javac} uses for
   * method references, so post-JIT the call costs the same as an ordinary lambda invocation. With
   * {@link #DIRECT_ADAPTERS}, {@code direct} builds it instead, from the method's handle: a lambda
   * of the caller's that {@code invokeExact}s it (see {@link #rethrow}).
   */
  public static <T> T adapt(
      MethodHandles.Lookup lookup,
      Method method,
      Class<T> samInterface,
      String samMethodName,
      MethodType samSignature,
      Function<MethodHandle, T> direct) {
    try {
      MethodHandle target = lookup.unreflect(method);
      if (DIRECT_ADAPTERS) {
        return direct.apply(target);
      }
      if (!lookup.hasFullPrivilegeAccess()) {
        // a module's provider, in another class loader's module: LambdaMetafactory needs a
        // full-privilege lookup, which jmush can't have there; the JDK's proxies need none (and
        // cost a little more per call -- module code isn't softcode's hot path)
        return MethodHandleProxies.asInterfaceInstance(samInterface, target);
      }
      CallSite site =
          LambdaMetafactory.metafactory(
              lookup,
              samMethodName,
              MethodType.methodType(samInterface),
              samSignature,
              target,
              target.type());
      return samInterface.cast(site.getTarget().invoke());
    } catch (Throwable t) {
      throw new IllegalStateException("Failed to adapt " + method, t);
    }
  }

  /**
   * For a direct adapter's {@code catch (Throwable t)} around {@code invokeExact}: throws {@code t}
   * as it is (the method can only throw what its own signature allows, so nothing checked is
   * hidden); declared to return, so the caller can write {@code throw rethrow(t)}.
   */
  public static RuntimeException rethrow(Throwable t) {
    throw ProviderSupport.<RuntimeException>sneaky(t);
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> E sneaky(Throwable t) throws E {
    throw (E) t;
  }
}
