package de.waterdu.atlantis.util.java;

import com.google.gson.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

/**
 * Reads types, finds classes and invokes methods with reflection.
 */
public final class ReflectionUtils {

    private ReflectionUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the generic type of the field as a Gson type. It keeps the type arguments of parameterized and generic
     * array types.
     *
     * @param field the field
     * @return the type of the field
     */
    public static Type getTypeForField(Field field) {
        var type = field.getGenericType();
        if (type instanceof ParameterizedType pType) {
            return TypeToken.getParameterized(pType.getRawType(), pType.getActualTypeArguments()).getType();
        } else if (type instanceof GenericArrayType gaType) {
            return TypeToken.getArray(gaType.getGenericComponentType()).getType();
        } else {
            return TypeToken.get(field.getType()).getType();
        }
    }

    /**
     * Gets a field that the class itself declares, for code that cannot handle a checked exception, such as a lambda.
     *
     * @param type the class that declares the field
     * @param name the name of the field
     * @return the field
     * @throws IllegalArgumentException if the class does not declare the field
     */
    public static Field declaredField(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            throw new IllegalArgumentException(type.getName() + " does not declare the field " + name, e);
        }
    }

    /**
     * Gets a field that the class or one of its superclasses declares, and makes it accessible. The search starts at
     * the class, so a field of a subclass hides a field of a superclass with the same name. Use it for editors that
     * set private fields by name.
     *
     * @param type the class to start the search at
     * @param name the name of the field
     * @return the accessible field
     * @throws IllegalArgumentException if no class in the hierarchy declares the field
     */
    public static Field field(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (var field : current.getDeclaredFields()) {
                if (field.getName().equals(name)) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }

        throw new IllegalArgumentException(type.getName() + " and its superclasses have no field " + name);
    }

    /**
     * Reads the value of a field, for code that cannot handle a checked exception, such as a lambda.
     *
     * @param field the field
     * @param target the object that holds the field, or {@code null} for a static field
     * @return the value of the field
     * @throws IllegalArgumentException if the field is not accessible
     */
    public static @Nullable Object read(Field field, @Nullable Object target) {
        try {
            return field.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalArgumentException("Cannot read the field " + field.getName(), e);
        }
    }

    /**
     * Writes the value of a field, for code that cannot handle a checked exception, such as a lambda.
     *
     * @param field the field
     * @param target the object that holds the field, or {@code null} for a static field
     * @param value the new value
     * @throws IllegalArgumentException if the field is not accessible
     */
    public static void write(Field field, @Nullable Object target, @Nullable Object value) {
        try {
            field.set(target, value);
        } catch (IllegalAccessException e) {
            throw new IllegalArgumentException("Cannot write the field " + field.getName(), e);
        }
    }

    /**
     * Checks if the class exists, without initializing it. An absent class is an expected result, so it is only
     * logged at debug level. A class that exists but cannot be linked is logged as a warning.
     *
     * @param classpath the binary name of the class
     * @return {@code true} if the class loader of Atlantis can load the class
     */
    public static boolean doesClassExist(String classpath) {
        try {
            Class.forName(classpath, false, ReflectionUtils.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            AtlantisLogger.debug("Class not found: {}", classpath);
            return false;
        } catch (LinkageError e) {
            AtlantisLogger.warn("Class " + classpath + " exists but cannot be loaded", e);
            return false;
        }
    }

    /**
     * Invokes the method and catches the errors of the call.
     *
     * @param method the method to invoke
     * @param object the object to invoke the method on, or {@code null} for a static method
     * @param args the arguments of the call
     * @param <T> the type of the result
     * @return the result, or {@code null} if the method is not accessible, the arguments do not match, or the
     *     method throws
     */
    @SuppressWarnings("unchecked")
    public static <T> T invokeSafely(Method method, Object object, Object... args) {
        try {
            return (T) method.invoke(object, args);
        } catch (ClassCastException | IllegalAccessException | IllegalArgumentException | NullPointerException | InvocationTargetException e) {
            AtlantisLogger.warn("Failed to invoke method " + method.getName() + " of " + method.getDeclaringClass().getSimpleName(), e);
            return null;
        }
    }
}
