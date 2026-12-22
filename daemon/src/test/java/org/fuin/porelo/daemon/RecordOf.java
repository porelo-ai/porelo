package org.fuin.porelo.daemon;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.WireRecord;
import org.jspecify.annotations.Nullable;

/** Makes a contract's record of the few members a test is about; every other one is empty. */
final class RecordOf {

    private RecordOf() {}

    /**
     * Makes a record.
     *
     * @param type Its type.
     * @param members The members that are not empty, by component name.
     * @return The record.
     */
    static <R extends WireRecord> R of(final Class<R> type, final Map<String, ?> members) {
        final List<@Nullable Object> values = new ArrayList<>();
        final List<Class<?>> types = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        for (final RecordComponent each : type.getRecordComponents()) {
            names.add(each.getName());
            types.add(each.getType());
            values.add(
                    members.containsKey(each.getName())
                            ? members.get(each.getName())
                            : empty(each));
        }
        if (!names.containsAll(members.keySet())) {
            throw new IllegalArgumentException(type.getSimpleName() + " lacks one of " + members);
        }
        try {
            return type.getDeclaredConstructor(types.toArray(Class<?>[]::new))
                    .newInstance(values.toArray());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(type.getSimpleName() + " cannot be made", ex);
        }
    }

    private static @Nullable Object empty(final RecordComponent component) {
        if (component.getAnnotatedType().isAnnotationPresent(Nullable.class)) {
            return null;
        }
        final Class<?> type = component.getType();
        if (type == String.class) {
            return "";
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == List.class) {
            return List.of();
        }
        return type == Map.class ? Map.of() : null;
    }
}
