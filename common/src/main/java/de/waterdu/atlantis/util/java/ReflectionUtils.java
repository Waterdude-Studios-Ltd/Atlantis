package de.waterdu.atlantis.util.java;

import com.google.gson.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;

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
     * Checks if the class exists, without initializing it.
     *
     * @param classpath the binary name of the class
     * @return {@code true} if the class loader of Atlantis can load the class
     */
    public static boolean doesClassExist(String classpath) {
        try {
            Class.forName(classpath, false, ReflectionUtils.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            AtlantisLogger.warn("Class not found: " + classpath, e);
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
