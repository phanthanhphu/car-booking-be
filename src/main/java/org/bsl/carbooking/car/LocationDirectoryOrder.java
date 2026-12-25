package org.bsl.carbooking.car;

import java.util.*;

/** Deterministic directory ordering, independent of UI sorting and filtering. */
public final class LocationDirectoryOrder {
    private LocationDirectoryOrder() {}
    public record Entry(String id, String name, Integer rank) {}
    public static final Comparator<Entry> ORDER = Comparator
            .comparing((Entry e) -> LocationOrderPolicy.validOrder(e.rank()) ? e.rank() : null,
                    Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(e -> Objects.toString(e.name(), ""), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Entry::id, Comparator.nullsLast(Comparator.naturalOrder()));

    public static List<Entry> ordered(List<Entry> entries) {
        return entries.stream().sorted(ORDER).toList();
    }

    /** The caller must provide the neighbor it saw, to avoid swapping a stale UI row. */
    public static <T> boolean move(List<T> ordered, T target, T expectedNeighbor, int direction) {
        if (direction != -1 && direction != 1) return false;
        int index = ordered.indexOf(target), other = index + direction;
        if (index < 0 || other < 0 || other >= ordered.size()
                || !Objects.equals(ordered.get(other), expectedNeighbor)) return false;
        Collections.swap(ordered, index, other);
        return true;
    }
}
