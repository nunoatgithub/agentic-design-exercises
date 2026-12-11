package httpserver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/** A multi-valued map of HTTP headers whose names are compared case-insensitively. */
public final class Headers {

    private final Map<String, List<String>> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    /** Adds a value, keeping any values already present for the name. */
    public Headers add(String name, String value) {
        values.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
        return this;
    }

    /** Replaces all values for the name with a single value. */
    public Headers set(String name, String value) {
        List<String> list = new ArrayList<>();
        list.add(value);
        values.put(name, list);
        return this;
    }

    public Headers remove(String name) {
        values.remove(name);
        return this;
    }

    /** The first value for the name, if any. */
    public Optional<String> first(String name) {
        List<String> list = values.get(name);
        return list == null || list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    /** All values for the name, in the order they were added (empty if none). */
    public List<String> all(String name) {
        List<String> list = values.get(name);
        return list == null ? List.of() : Collections.unmodifiableList(list);
    }

    public boolean contains(String name) {
        return values.containsKey(name);
    }

    public Set<String> names() {
        return Collections.unmodifiableSet(values.keySet());
    }

    /** Calls the action once per (name, value) pair. */
    public void forEach(BiConsumer<String, String> action) {
        values.forEach((name, list) -> list.forEach(value -> action.accept(name, value)));
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
