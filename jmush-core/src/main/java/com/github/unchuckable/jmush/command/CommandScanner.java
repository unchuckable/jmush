package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.functions.ProviderSupport;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds {@link CommandEntry}s from the {@link MushCommand} methods of command provider classes, as
 * {@code FunctionRegistry} does for functions. A handler declares the parts of the {@link
 * CommandCall} it uses as its parameters, in any order:
 *
 * <ul>
 *   <li>{@link ExecutionContext}: {@link CommandCall#ctx()}
 *   <li>{@link MushObject}: {@link CommandCall#player()}, who runs the command (C's {@code player};
 *       the rarely needed cause is the context's enactor)
 *   <li>{@link Database}: the context's database
 *   <li>{@code int}: {@link CommandCall#key()}
 *   <li>{@code String}: the first is {@link CommandCall#arg1()}, a second {@link
 *       CommandCall#arg2()} -- as many as the calling sequence has ({@code NO_ARGS} none, {@code
 *       ONE_ARG} one, {@code TWO_ARG} two, with {@code ARGV} one)
 *   <li>{@code List<String>}: {@link CommandCall#args()}, only with {@link CallSequence#ARGV}
 *   <li>{@link CommandCall}: the whole call, e.g. for helpers that take it
 * </ul>
 *
 * Each type at most once (strings twice). A handler taking just the {@code CommandCall} is adapted
 * by {@code LambdaMetafactory}; any other is a method handle reading those parts from the call,
 * built once here, so a call does no reflection either way.
 */
public final class CommandScanner {

  private static final MethodType HANDLER_SHAPE =
      MethodType.methodType(void.class, CommandCall.class);

  private static final MethodHandle CTX = accessor("ctx", ExecutionContext.class);
  private static final MethodHandle PLAYER = accessor("player", MushObject.class);
  private static final MethodHandle DATABASE = database();
  private static final MethodHandle KEY = accessor("key", int.class);
  private static final MethodHandle ARG1 = accessor("arg1", String.class);
  private static final MethodHandle ARG2 = accessor("arg2", String.class);
  private static final MethodHandle ARGS = accessor("args", List.class);

  private CommandScanner() {
    // static helpers, do not instantiate
  }

  /**
   * The commands the providers' {@code @MushCommand} methods declare, by name ({@code
   * getDeclaredMethods()} has no order).
   *
   * @throws IllegalArgumentException if a provider breaks the static-provider convention, a handler
   *     isn't a {@code static void} method whose parameters follow the rules above for each of its
   *     commands' calling sequences, or a switch table is given twice or names no {@code static
   *     final List<Switch>} field
   * @throws IllegalStateException if two methods declare the same command name
   */
  public static List<CommandEntry> scan(Class<?>... providers) {
    Map<String, Method> declaredBy = new HashMap<>();
    List<CommandEntry> entries = new ArrayList<>();
    for (Class<?> provider : providers) {
      ProviderSupport.checkConvention(provider, "@MushCommand");
      MethodHandles.Lookup lookup = ProviderSupport.lookup(provider);
      for (Method method : provider.getDeclaredMethods()) {
        MushCommand[] commands = method.getAnnotationsByType(MushCommand.class);
        if (commands.length == 0) {
          continue;
        }
        if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class) {
          throw new IllegalArgumentException(
              "@MushCommand handler must be a static void method: " + method);
        }
        CommandHandler handler = handler(lookup, method);
        for (MushCommand command : commands) {
          checkArguments(method, command);
          Method previous = declaredBy.putIfAbsent(command.name(), method);
          if (previous != null) {
            throw new IllegalStateException(
                "Duplicate @MushCommand name '"
                    + command.name()
                    + "': "
                    + previous
                    + " and "
                    + method);
          }
          entries.add(
              new CommandEntry(
                  command.name(),
                  switches(lookup, provider, method, command),
                  command.perms(),
                  command.key(),
                  command.callSequence(),
                  handler));
        }
      }
    }
    entries.sort(Comparator.comparing(CommandEntry::name));
    return List.copyOf(entries);
  }

  /** The handler for {@code method}: a lambda for {@code (CommandCall)}, else bound parameters. */
  private static CommandHandler handler(MethodHandles.Lookup lookup, Method method) {
    Class<?>[] types = method.getParameterTypes();
    if (types.length == 1 && types[0] == CommandCall.class) {
      return ProviderSupport.adapt(
          lookup,
          method,
          CommandHandler.class,
          "handle",
          HANDLER_SHAPE,
          mh ->
              call -> {
                try {
                  mh.invokeExact(call);
                } catch (Throwable t) {
                  throw ProviderSupport.rethrow(t);
                }
              });
    }
    Type[] generic = method.getGenericParameterTypes();
    MethodHandle[] parts = new MethodHandle[types.length];
    int strings = 0;
    for (int i = 0; i < types.length; i++) {
      MethodHandle part;
      if (types[i] == ExecutionContext.class) {
        part = CTX;
      } else if (types[i] == MushObject.class) {
        part = PLAYER;
      } else if (types[i] == Database.class) {
        part = DATABASE;
      } else if (types[i] == int.class) {
        part = KEY;
      } else if (types[i] == String.class) {
        if (strings == 2) {
          throw new IllegalArgumentException(
              "@MushCommand handler has more than two strings: " + method);
        }
        part = strings++ == 0 ? ARG1 : ARG2;
      } else if (types[i] == List.class && isListOfString(generic[i])) {
        part = ARGS;
      } else if (types[i] == CommandCall.class) {
        part = MethodHandles.identity(CommandCall.class);
      } else {
        throw new IllegalArgumentException(
            "@MushCommand handler parameter "
                + generic[i].getTypeName()
                + " can't be bound: "
                + method);
      }
      for (int j = 0; j < i; j++) {
        if (parts[j] == part && part != ARG1 && part != ARG2) {
          throw new IllegalArgumentException(
              "@MushCommand handler takes " + generic[i].getTypeName() + " twice: " + method);
        }
      }
      parts[i] = part;
    }
    MethodHandle target;
    try {
      target = lookup.unreflect(method);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Failed to adapt " + method, e);
    }
    // every parameter reads its part of the same call: (CommandCall, ..., CommandCall) ->
    // (CommandCall)
    MethodHandle bound =
        MethodHandles.permuteArguments(
            MethodHandles.filterArguments(target, 0, parts), HANDLER_SHAPE, new int[types.length]);
    return new BoundHandler(bound);
  }

  private static boolean isListOfString(Type type) {
    return type instanceof ParameterizedType p
        && p.getActualTypeArguments().length == 1
        && p.getActualTypeArguments()[0] == String.class;
  }

  /** The handler's strings and list against what {@code command}'s calling sequence passes. */
  private static void checkArguments(Method method, MushCommand command) {
    int strings = 0;
    boolean list = false;
    for (Class<?> type : method.getParameterTypes()) {
      strings += type == String.class ? 1 : 0;
      list |= type == List.class;
    }
    int sequence = command.callSequence();
    boolean argv = (sequence & CallSequence.ARGV) != 0;
    int allowed =
        switch (sequence & CallSequence.NARG_MASK) {
          case CallSequence.NO_ARGS -> 0;
          case CallSequence.ONE_ARG -> 1;
          default -> argv ? 1 : 2;
        };
    if (strings > allowed || (list && !argv)) {
      throw new IllegalArgumentException(
          "@MushCommand "
              + command.name()
              + ": its calling sequence passes "
              + allowed
              + " string(s)"
              + (argv ? " and a list" : "")
              + ", the handler takes "
              + strings
              + (list ? " and a list" : "")
              + ": "
              + method);
    }
  }

  private static MethodHandle accessor(String name, Class<?> type) {
    try {
      return MethodHandles.lookup()
          .findVirtual(CommandCall.class, name, MethodType.methodType(type));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static MethodHandle database() {
    try {
      MethodHandle database =
          MethodHandles.lookup()
              .findVirtual(
                  ExecutionContext.class, "database", MethodType.methodType(Database.class));
      return MethodHandles.filterReturnValue(CTX, database);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  /** A handler with bound parameters: the composed handle, {@code (CommandCall)void}. */
  private record BoundHandler(MethodHandle target) implements CommandHandler {
    @Override
    public void handle(CommandCall call) {
      try {
        target.invokeExact(call);
      } catch (RuntimeException | Error e) {
        throw e;
      } catch (Throwable t) {
        throw new IllegalStateException(t);
      }
    }
  }

  private static List<Switch> switches(
      MethodHandles.Lookup lookup, Class<?> provider, Method method, MushCommand command) {
    if (command.switchTable().isEmpty()) {
      List<Switch> switches = new ArrayList<>();
      for (CommandSwitch sw : command.switches()) {
        switches.add(
            new Switch(
                sw.name(),
                sw.minLength(),
                sw.perms(),
                sw.key() | (sw.multiple() ? Switch.MULTIPLE : 0)));
      }
      return switches;
    }
    if (command.switches().length > 0) {
      throw new IllegalArgumentException(
          "@MushCommand " + command.name() + " has both switches and a switchTable: " + method);
    }
    try {
      Field field = provider.getDeclaredField(command.switchTable());
      if (!Modifier.isStatic(field.getModifiers())
          || !Modifier.isFinal(field.getModifiers())
          || field.getType() != List.class) {
        throw new IllegalArgumentException(
            "switchTable must name a static final List<Switch>: " + field);
      }
      List<?> table = (List<?>) lookup.unreflectGetter(field).invoke();
      List<Switch> switches = new ArrayList<>();
      for (Object sw : table) {
        switches.add((Switch) sw);
      }
      return switches;
    } catch (NoSuchFieldException e) {
      throw new IllegalArgumentException(
          "@MushCommand " + command.name() + ": no switch table " + command.switchTable(), e);
    } catch (IllegalArgumentException | ClassCastException e) {
      throw e instanceof IllegalArgumentException iae
          ? iae
          : new IllegalArgumentException("switchTable holds a non-Switch: " + method, e);
    } catch (Throwable t) {
      throw new IllegalStateException("can't read switch table of " + method, t);
    }
  }
}
