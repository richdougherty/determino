package nz.rd.determino.guest;

import java.io.ObjectStreamClass;
import java.io.ObjectStreamField;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.nio.ByteBuffer;

/** Makes a record of what an object stream had for it. */
final class Records {
    private Records() {}

    /**
     * The canonical constructor called with each component's value by its name, or the type's zero where the stream has
     * none (Java Object Serialization Specification 1.13). {@code primitives} are the stream's primitive fields as it
     * has them, each at its field's offset; {@code objects} the others, in the order of the fields.
     */
    static Object make(ObjectStreamClass in, byte[] primitives, Object[] objects) throws Throwable {
        Class<?> type = in.forClass();
        ObjectStreamField[] fields = in.getFields();
        RecordComponent[] parts = type.getRecordComponents();
        Class<?>[] types = new Class<?>[parts.length];
        Object[] values = new Object[parts.length];
        for (int i = 0; i < parts.length; i++) {
            types[i] = parts[i].getType();
            values[i] = value(parts[i], fields, primitives, objects);
        }
        Constructor<?> canonical = type.getDeclaredConstructor(types);
        canonical.setAccessible(true);
        try {
            return canonical.newInstance(values);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Object value(RecordComponent part, ObjectStreamField[] fields, byte[] primitives, Object[] objects) {
        Class<?> type = part.getType();
        ByteBuffer from = ByteBuffer.wrap(type.isPrimitive() ? new byte[8] : primitives); // zeros, if the stream has none
        int object = 0;
        for (ObjectStreamField f : fields) { // whose types fit the class's own fields: ObjectStreamClass has seen to it
            if (f.getName().equals(part.getName())) {
                if (!type.isPrimitive()) {
                    return objects[object];
                }
                from = ByteBuffer.wrap(primitives).position(f.getOffset());
            }
            object += f.isPrimitive() ? 0 : 1;
        }
        return switch (type.getName()) {
            case "boolean" -> from.get() != 0;
            case "byte" -> from.get();
            case "char" -> from.getChar();
            case "short" -> from.getShort();
            case "int" -> from.getInt();
            case "long" -> from.getLong();
            case "float" -> from.getFloat();
            case "double" -> from.getDouble();
            default -> null;
        };
    }
}
