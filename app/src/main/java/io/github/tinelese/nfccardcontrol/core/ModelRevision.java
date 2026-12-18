package io.github.tinelese.nfccardcontrol.core;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** A nonblocking read stamp; mutation is announced before touching model evidence. */
final class ModelRevision {
    private final AtomicLong revision = new AtomicLong();
    private final AtomicInteger writers = new AtomicInteger();

    long stable() {
        long before = revision.get();
        return writers.get() == 0 && revision.get() == before && writers.get() == 0 ? before : -1;
    }
    Write write() {
        writers.incrementAndGet(); revision.incrementAndGet(); return new Write();
    }
    final class Write implements AutoCloseable {
        private boolean closed;
        @Override public void close() {
            if (closed) return;
            closed = true; revision.incrementAndGet(); writers.decrementAndGet();
        }
    }

    /** AbstractList routes iterators, sublists and collection default mutations through
     * these primitives. Readers still use the owning engine thread for model traversal. */
    static final class List<E> extends AbstractList<E> implements RandomAccess {
        private final java.util.List<E> values;
        private final ModelRevision revision;
        private final Object lock;
        List(ModelRevision revision) { this(new ArrayList<>(),revision,new Object()); }
        private List(java.util.List<E> values,ModelRevision revision,Object lock) {
            this.values = values; this.revision = revision; this.lock = lock;
        }
        @Override public E get(int index) { synchronized (lock) { return values.get(index); } }
        @Override public int size() { synchronized (lock) { return values.size(); } }
        @Override public E set(int index,E value) { synchronized (lock) {
            E previous = values.get(index);
            if (Objects.equals(previous,value)) return previous;
            try (var ignored = revision.write()) { return values.set(index,value); }
        } }
        @Override public void add(int index,E value) { synchronized (lock) {
            if (index < 0 || index > values.size()) throw new IndexOutOfBoundsException(Integer.toString(index));
            try (var ignored = revision.write()) { values.add(index,value); modCount++; }
        } }
        @Override public E remove(int index) { synchronized (lock) {
            values.get(index); // reject an invalid mutation without publishing a new version
            try (var ignored = revision.write()) { E removed = values.remove(index); modCount++; return removed; }
        } }
        @Override public void clear() { synchronized (lock) {
            if (values.isEmpty()) return;
            try (var ignored = revision.write()) { values.clear(); modCount++; }
        } }
        @Override public boolean addAll(Collection<? extends E> items) { synchronized (lock) { return addAll(values.size(),items); } }
        @Override public boolean addAll(int index,Collection<? extends E> items) { synchronized (lock) {
            try (var ignored = revision.write()) { boolean changed = values.addAll(index,items); if (changed) modCount++; return changed; }
        } }
        @Override public boolean removeIf(Predicate<? super E> filter) { synchronized (lock) {
            try (var ignored = revision.write()) { boolean changed = values.removeIf(filter); if (changed) modCount++; return changed; }
        } }
        @Override public boolean removeAll(Collection<?> items) { synchronized (lock) {
            try (var ignored = revision.write()) { boolean changed = values.removeAll(items); if (changed) modCount++; return changed; }
        } }
        @Override public boolean retainAll(Collection<?> items) { synchronized (lock) {
            try (var ignored = revision.write()) { boolean changed = values.retainAll(items); if (changed) modCount++; return changed; }
        } }
        @Override public void replaceAll(UnaryOperator<E> operator) { synchronized (lock) {
            try (var ignored = revision.write()) { values.replaceAll(operator); }
        } }
        @Override public void sort(Comparator<? super E> order) { synchronized (lock) {
            try (var ignored = revision.write()) { values.sort(order); modCount++; }
        } }
        @Override public java.util.List<E> subList(int from,int to) { synchronized (lock) {
            return new List<>(values.subList(from,to),revision,lock);
        } }
    }
}
