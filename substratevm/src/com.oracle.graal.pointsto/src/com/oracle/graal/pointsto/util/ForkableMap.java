/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.graal.pointsto.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * A mutable hash map whose {@link #fork()} takes constant time: the original and the fork share
 * all their entries, and each later change copies only the path of trie nodes it touches. This
 * keeps many slightly different copies of one large map cheap, such as the per-branch states of a
 * graph walk over a method with thousands of branches.
 * <p>
 * Keys are compared with {@link Object#equals} and {@link Object#hashCode}. Null keys and null
 * values are not supported. A map must not be used by more than one thread at a time, but a map
 * and its forks may be used by different threads.
 */
public final class ForkableMap<K, V> {

    private static final int BITS = 5;
    private static final int MASK = (1 << BITS) - 1;
    /** A trie node at or past this shift has used up all hash bits and lists its entries. */
    private static final int COLLISION_SHIFT = 32;

    /** Identifies the trie nodes a map may change in place: those it created since its last fork. */
    private static final class Owner {
    }

    /**
     * A trie node. Slots {@code 2i} and {@code 2i + 1} of {@link #slots} hold the key and value of
     * the i-th entry, or {@code null} and a child node. Below {@link #COLLISION_SHIFT} the entries
     * are ordered by the hash bits in {@link #bitmap}; at it, the node lists entries with equal
     * hashes and has no bitmap.
     */
    private static final class Trie {
        final Owner owner;
        int bitmap;
        Object[] slots;

        Trie(Owner owner, int bitmap, Object[] slots) {
            this.owner = owner;
            this.bitmap = bitmap;
            this.slots = slots;
        }
    }

    private static final Object[] EMPTY = new Object[0];

    private Owner owner;
    private Trie root;
    private int size;
    /** Set by the recursive put and remove when the number of entries changed. */
    private boolean sizeChanged;

    public ForkableMap() {
        this.owner = new Owner();
        this.root = new Trie(owner, 0, EMPTY);
    }

    private ForkableMap(Trie root, int size) {
        this.owner = new Owner();
        this.root = root;
        this.size = size;
    }

    /** Returns a map with the same entries. Later changes to either map do not affect the other. */
    public ForkableMap<K, V> fork() {
        /* Neither map owns the current nodes any more, so both copy before they change one. */
        owner = new Owner();
        return new ForkableMap<>(root, size);
    }

    public int size() {
        return size;
    }

    private static int hash(Object key) {
        int h = key.hashCode();
        /* Spread the bits: identity hash codes can differ only in some bits. */
        h *= 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    public boolean containsKey(K key) {
        return get(key) != null;
    }

    @SuppressWarnings("unchecked")
    public V get(Object key) {
        int h = hash(key);
        Trie t = root;
        for (int shift = 0;; shift += BITS) {
            Object[] a = t.slots;
            if (shift >= COLLISION_SHIFT) {
                for (int i = 0; i < a.length; i += 2) {
                    if (key.equals(a[i])) {
                        return (V) a[i + 1];
                    }
                }
                return null;
            }
            int bit = 1 << ((h >>> shift) & MASK);
            if ((t.bitmap & bit) == 0) {
                return null;
            }
            int idx = 2 * Integer.bitCount(t.bitmap & (bit - 1));
            Object k = a[idx];
            if (k == null) {
                t = (Trie) a[idx + 1];
            } else {
                return key.equals(k) ? (V) a[idx + 1] : null;
            }
        }
    }

    /** Associates {@code value} with {@code key}. */
    public void put(K key, V value) {
        assert key != null && value != null;
        sizeChanged = false;
        root = put(root, 0, hash(key), key, value);
        if (sizeChanged) {
            size++;
        }
    }

    /** Removes the entry for {@code key}, if there is one. */
    public void remove(Object key) {
        sizeChanged = false;
        root = remove(root, 0, hash(key), key);
        if (sizeChanged) {
            size--;
        }
    }

    /** Returns the keys, in no particular order, in a list that later changes do not affect. */
    public List<K> keys() {
        List<K> keys = new ArrayList<>(size);
        forEach((k, v) -> keys.add(k));
        return keys;
    }

    public void forEach(BiConsumer<? super K, ? super V> action) {
        forEach(root, action);
    }

    @SuppressWarnings("unchecked")
    private void forEach(Trie t, BiConsumer<? super K, ? super V> action) {
        Object[] a = t.slots;
        for (int i = 0; i < a.length; i += 2) {
            if (a[i] == null) {
                forEach((Trie) a[i + 1], action);
            } else {
                action.accept((K) a[i], (V) a[i + 1]);
            }
        }
    }

    private Trie editable(Trie t) {
        return t.owner == owner ? t : new Trie(owner, t.bitmap, t.slots.clone());
    }

    private Trie put(Trie t, int shift, int h, Object key, Object value) {
        Object[] a = t.slots;
        if (shift >= COLLISION_SHIFT) {
            for (int i = 0; i < a.length; i += 2) {
                if (key.equals(a[i])) {
                    if (a[i + 1] == value) {
                        return t;
                    }
                    Trie e = editable(t);
                    e.slots[i + 1] = value;
                    return e;
                }
            }
            Object[] na = Arrays.copyOf(a, a.length + 2);
            na[a.length] = key;
            na[a.length + 1] = value;
            sizeChanged = true;
            return replaceSlots(t, 0, na);
        }
        int bit = 1 << ((h >>> shift) & MASK);
        int idx = 2 * Integer.bitCount(t.bitmap & (bit - 1));
        if ((t.bitmap & bit) == 0) {
            Object[] na = new Object[a.length + 2];
            System.arraycopy(a, 0, na, 0, idx);
            na[idx] = key;
            na[idx + 1] = value;
            System.arraycopy(a, idx, na, idx + 2, a.length - idx);
            sizeChanged = true;
            return replaceSlots(t, t.bitmap | bit, na);
        }
        Object k = a[idx];
        Object v = a[idx + 1];
        if (k == null) {
            Trie child = (Trie) v;
            Trie newChild = put(child, shift + BITS, h, key, value);
            if (newChild == child) {
                return t;
            }
            Trie e = editable(t);
            e.slots[idx + 1] = newChild;
            return e;
        }
        if (key.equals(k)) {
            if (v == value) {
                return t;
            }
            Trie e = editable(t);
            e.slots[idx + 1] = value;
            return e;
        }
        Trie sub = pair(shift + BITS, hash(k), k, v, h, key, value);
        sizeChanged = true;
        Trie e = editable(t);
        e.slots[idx] = null;
        e.slots[idx + 1] = sub;
        return e;
    }

    private Trie replaceSlots(Trie t, int bitmap, Object[] slots) {
        if (t.owner == owner) {
            t.bitmap = bitmap;
            t.slots = slots;
            return t;
        }
        return new Trie(owner, bitmap, slots);
    }

    /** A new subtree that holds two entries with different keys. */
    private Trie pair(int shift, int h1, Object k1, Object v1, int h2, Object k2, Object v2) {
        if (shift >= COLLISION_SHIFT) {
            return new Trie(owner, 0, new Object[]{k1, v1, k2, v2});
        }
        int b1 = (h1 >>> shift) & MASK;
        int b2 = (h2 >>> shift) & MASK;
        if (b1 == b2) {
            return new Trie(owner, 1 << b1, new Object[]{null, pair(shift + BITS, h1, k1, v1, h2, k2, v2)});
        }
        Object[] a = b1 < b2 ? new Object[]{k1, v1, k2, v2} : new Object[]{k2, v2, k1, v1};
        return new Trie(owner, (1 << b1) | (1 << b2), a);
    }

    private Trie remove(Trie t, int shift, int h, Object key) {
        Object[] a = t.slots;
        if (shift >= COLLISION_SHIFT) {
            for (int i = 0; i < a.length; i += 2) {
                if (key.equals(a[i])) {
                    sizeChanged = true;
                    return replaceSlots(t, 0, without(a, i));
                }
            }
            return t;
        }
        int bit = 1 << ((h >>> shift) & MASK);
        if ((t.bitmap & bit) == 0) {
            return t;
        }
        int idx = 2 * Integer.bitCount(t.bitmap & (bit - 1));
        Object k = a[idx];
        if (k == null) {
            Trie child = (Trie) a[idx + 1];
            Trie newChild = remove(child, shift + BITS, h, key);
            if (newChild == child && !sizeChanged) {
                return t;
            }
            if (newChild.slots.length == 0) {
                return replaceSlots(t, t.bitmap & ~bit, without(a, idx));
            }
            if (newChild == child) {
                return t;
            }
            Trie e = editable(t);
            e.slots[idx + 1] = newChild;
            return e;
        }
        if (!key.equals(k)) {
            return t;
        }
        sizeChanged = true;
        return replaceSlots(t, t.bitmap & ~bit, without(a, idx));
    }

    private static Object[] without(Object[] a, int idx) {
        if (a.length == 2) {
            return EMPTY;
        }
        Object[] na = new Object[a.length - 2];
        System.arraycopy(a, 0, na, 0, idx);
        System.arraycopy(a, idx + 2, na, idx, a.length - idx - 2);
        return na;
    }
}
