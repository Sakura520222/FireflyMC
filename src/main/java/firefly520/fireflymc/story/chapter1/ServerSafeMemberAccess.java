package firefly520.fireflymc.story.chapter1;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Dedicated-server-safe reflective invocation of optional third-party mod members using
 * {@link MethodHandles#publicLookup()}.
 *
 * <p>Unlike {@link Class#getMethod(String, Class[])} and {@link Class#getField(String)}, which
 * eagerly resolve every public method/field signature on the target class and crash a Dedicated
 * Server with {@link NoClassDefFoundError} whenever any unrelated member references a client-only
 * class (e.g., Supplementaries' {@code NoticeBoardBlockTile.getCachedPattern()} returning
 * {@code net.minecraft.client.resources.model.Material}), {@code MethodHandles.publicLookup()}
 * resolves only the single requested member descriptor.</p>
 */
public final class ServerSafeMemberAccess {
    private static final String CLIENT_PACKAGE_PREFIX = "net.minecraft.client.";
    private static final MethodHandles.Lookup PUBLIC_LOOKUP = MethodHandles.publicLookup();

    private static final ClassValue<ConcurrentMap<MethodKey, Optional<MethodHandle>>> VIRTUAL_CACHE =
        new ClassValue<>() {
            @Override
            protected ConcurrentMap<MethodKey, Optional<MethodHandle>> computeValue(Class<?> type) {
                return new ConcurrentHashMap<>();
            }
        };

    private static final ClassValue<ConcurrentMap<MethodKey, Optional<MethodHandle>>> STATIC_CACHE =
        new ClassValue<>() {
            @Override
            protected ConcurrentMap<MethodKey, Optional<MethodHandle>> computeValue(Class<?> type) {
                return new ConcurrentHashMap<>();
            }
        };

    private static final ClassValue<ConcurrentMap<FieldKey, Optional<MethodHandle>>> GETTER_CACHE =
        new ClassValue<>() {
            @Override
            protected ConcurrentMap<FieldKey, Optional<MethodHandle>> computeValue(Class<?> type) {
                return new ConcurrentHashMap<>();
            }
        };

    private ServerSafeMemberAccess() {}

    /**
     * Invokes a public virtual method returning {@code void} on {@code target}, resolving only the
     * exact {@code (methodName, methodType)} descriptor.
     *
     * @return {@code true} if the method existed and was invoked; {@code false} if the target class
     *     does not expose that public method signature
     */
    public static boolean invokeVoid(
        Object target,
        String methodName,
        MethodType methodType,
        Object... args
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(methodType, "methodType");
        if (methodType.returnType() != void.class) {
            throw new IllegalArgumentException("Expected void return type, got: " + methodType);
        }
        Optional<MethodHandle> handle = findVirtual(target.getClass(), methodName, methodType);
        if (handle.isEmpty()) {
            return false;
        }
        invokeHandle(handle.get(), target, methodName, args);
        return true;
    }

    /**
     * Invokes a public virtual method returning a value on {@code target}, resolving only the exact
     * {@code (methodName, methodType)} descriptor.
     *
     * @return an {@link Optional} containing the returned value (or empty if the method is absent
     *     or returned {@code null})
     */
    public static <T> Optional<T> invokeVirtual(
        Object target,
        String methodName,
        MethodType methodType,
        Class<T> expectedType,
        Object... args
    ) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(methodType, "methodType");
        Objects.requireNonNull(expectedType, "expectedType");
        Optional<MethodHandle> handle = findVirtual(target.getClass(), methodName, methodType);
        if (handle.isEmpty()) {
            return Optional.empty();
        }
        Object result = invokeHandle(handle.get(), target, methodName, args);
        if (result == null) {
            return Optional.empty();
        }
        return Optional.of(expectedType.cast(result));
    }

    /**
     * Reads a public {@code boolean} field on {@code target}, resolving only the exact field name
     * and {@code boolean} descriptor.
     */
    public static Optional<Boolean> getBooleanField(Object target, String fieldName) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(fieldName, "fieldName");
        Optional<MethodHandle> handle = findGetter(target.getClass(), fieldName, boolean.class);
        if (handle.isEmpty()) {
            return Optional.empty();
        }
        Object result = invokeHandle(handle.get(), target, fieldName);
        return result instanceof Boolean value ? Optional.of(value) : Optional.empty();
    }

    /**
     * Invokes a public static method returning a value on {@code targetClass}, resolving only the
     * exact {@code (methodName, methodType)} descriptor via {@link MethodHandles#publicLookup()}.
     */
    public static <T> Optional<T> invokeStatic(
        Class<?> targetClass,
        String methodName,
        MethodType methodType,
        Class<T> expectedType,
        Object... args
    ) {
        Objects.requireNonNull(targetClass, "targetClass");
        Objects.requireNonNull(methodName, "methodName");
        Objects.requireNonNull(methodType, "methodType");
        Objects.requireNonNull(expectedType, "expectedType");
        Optional<MethodHandle> handle = findStatic(targetClass, methodName, methodType);
        if (handle.isEmpty()) {
            return Optional.empty();
        }
        try {
            Object result = handle.get().invokeWithArguments(args);
            if (result == null) {
                return Optional.empty();
            }
            return Optional.of(expectedType.cast(result));
        } catch (Throwable failure) {
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                "Failed invoking static " + targetClass.getName() + "." + methodName, failure);
        }
    }

    static Optional<MethodHandle> findStatic(
        Class<?> targetClass,
        String methodName,
        MethodType methodType
    ) {
        assertServerSafeType(methodType.returnType());
        for (Class<?> param : methodType.parameterArray()) {
            assertServerSafeType(param);
        }
        MethodKey key = new MethodKey(methodName, methodType);
        return STATIC_CACHE.get(targetClass).computeIfAbsent(key, ignored -> {
            try {
                return Optional.of(PUBLIC_LOOKUP.findStatic(targetClass, methodName, methodType));
            } catch (NoSuchMethodException | IllegalAccessException unavailable) {
                return Optional.empty();
            }
        });
    }

    static Optional<MethodHandle> findVirtual(
        Class<?> targetClass,
        String methodName,
        MethodType methodType
    ) {
        assertServerSafeType(methodType.returnType());
        for (Class<?> param : methodType.parameterArray()) {
            assertServerSafeType(param);
        }
        MethodKey key = new MethodKey(methodName, methodType);
        return VIRTUAL_CACHE.get(targetClass).computeIfAbsent(key, ignored -> {
            try {
                return Optional.of(PUBLIC_LOOKUP.findVirtual(targetClass, methodName, methodType));
            } catch (NoSuchMethodException | IllegalAccessException unavailable) {
                return Optional.empty();
            }
        });
    }

    static Optional<MethodHandle> findGetter(
        Class<?> targetClass,
        String fieldName,
        Class<?> fieldType
    ) {
        assertServerSafeType(fieldType);
        FieldKey key = new FieldKey(fieldName, fieldType);
        return GETTER_CACHE.get(targetClass).computeIfAbsent(key, ignored -> {
            try {
                return Optional.of(PUBLIC_LOOKUP.findGetter(targetClass, fieldName, fieldType));
            } catch (NoSuchFieldException | IllegalAccessException unavailable) {
                return Optional.empty();
            }
        });
    }

    private static Object invokeHandle(
        MethodHandle handle,
        Object target,
        String memberName,
        Object... args
    ) {
        Object[] allArgs = new Object[args.length + 1];
        allArgs[0] = target;
        if (args.length > 0) {
            System.arraycopy(args, 0, allArgs, 1, args.length);
        }
        try {
            return handle.invokeWithArguments(allArgs);
        } catch (RuntimeException | Error fatal) {
            throw fatal;
        } catch (Throwable checked) {
            throw new IllegalStateException(
                "Unexpected checked exception invoking " + target.getClass().getName() + "#" + memberName,
                checked
            );
        }
    }

    private static void assertServerSafeType(Class<?> type) {
        if (type.getName().startsWith(CLIENT_PACKAGE_PREFIX)) {
            throw new IllegalArgumentException(
                "Refusing to resolve client-only type on server path: " + type.getName());
        }
    }

    private record MethodKey(String name, MethodType type) {}

    private record FieldKey(String name, Class<?> type) {}
}
