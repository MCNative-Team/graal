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
package com.oracle.graal.pointsto.reports;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.flow.MethodFlowsGraph;
import com.oracle.graal.pointsto.flow.MethodTypeFlow;
import com.oracle.graal.pointsto.flow.TypeFlow;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.PointsToAnalysisMethod;

import jdk.graal.compiler.nodes.EncodedGraph;

/**
 * Estimates how much heap the encoded graphs retain at the end of the analysis, next to the live
 * heap and the number of type flows. Sizes are shallow estimates that assume 4-byte (compressed)
 * references, 12-byte object headers and 16-byte array headers. Objects that a graph references
 * through {@link EncodedGraph#getObjects()} are counted, not sized: many of them (types, methods,
 * constants) are shared with the rest of the builder.
 */
public final class AnalysisGraphMemoryReport {

    private static final int REF = 4;

    private AnalysisGraphMemoryReport() {
    }

    private static final class Bucket {
        long methods;
        long parsedGraphs;
        long parsedBytes;
        long analyzedGraphs;
        long analyzedBytes;
        long flows;
        long nodeFlows;

        long graphBytes() {
            return parsedBytes + analyzedBytes;
        }
    }

    private static long align(long size) {
        return (size + 7) & ~7L;
    }

    private static long arrayBytes(long length, int elementBytes) {
        return align(16 + length * elementBytes);
    }

    /** Shallow bytes of one graph: the object, its encoding, objects array and decode cache. */
    private static long graphBytes(EncodedGraph graph) {
        long size = align(12 + 9 * REF);
        size += arrayBytes(graph.getEncoding().length, 1);
        size += arrayBytes(graph.getNumObjects(), REF);
        int cached = graph.getNodeStartOffsetsCacheLength();
        if (cached >= 0) {
            size += arrayBytes(cached, 4);
        }
        if (graph.isRecordingInlinedMethods()) {
            size += align(16 + 2 * REF) + arrayBytes(graph.getInlinedMethods().size(), REF);
        }
        return size;
    }

    private static String origin(AnalysisMethod method) {
        String name = method.getDeclaringClass().toJavaName(true);
        String[] parts = name.split("\\.");
        return parts.length >= 3 ? parts[0] + "." + parts[1] : name;
    }

    public static void print(BigBang bb, PrintStream out) {
        Runtime runtime = Runtime.getRuntime();
        System.gc();
        System.gc();
        long liveHeap = runtime.totalMemory() - runtime.freeMemory();

        Set<EncodedGraph> seenGraphs = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Object, Boolean> seenObjects = new IdentityHashMap<>();
        Map<String, long[]> objectClasses = new HashMap<>();
        Map<String, Bucket> buckets = new HashMap<>();
        Bucket total = new Bucket();
        long decodeCacheBytes = 0;
        long encodingBytes = 0;
        long objectRefs = 0;

        for (AnalysisMethod method : bb.getUniverse().getMethods()) {
            Bucket bucket = buckets.computeIfAbsent(origin(method), k -> new Bucket());
            long[] parsed = new long[2];
            long[] analyzed = new long[2];
            long[] extra = new long[3];
            method.forEachRetainedGraph(graph -> {
                if (seenGraphs.add(graph)) {
                    parsed[0]++;
                    parsed[1] += graphBytes(graph);
                    countGraphInternals(graph, extra, seenObjects, objectClasses);
                }
            }, graph -> {
                if (seenGraphs.add(graph)) {
                    analyzed[0]++;
                    analyzed[1] += graphBytes(graph);
                    countGraphInternals(graph, extra, seenObjects, objectClasses);
                }
            });
            decodeCacheBytes += extra[0];
            encodingBytes += extra[1];
            objectRefs += extra[2];

            long flows = 0;
            long nodeFlows = 0;
            if (method instanceof PointsToAnalysisMethod ptaMethod) {
                MethodTypeFlow typeFlow = ptaMethod.getTypeFlow();
                if (typeFlow != null && typeFlow.flowsGraphCreated()) {
                    MethodFlowsGraph flowsGraph = typeFlow.getMethodFlowsGraph();
                    for (TypeFlow<?> flow : flowsGraph.flows()) {
                        flows++;
                    }
                    nodeFlows = flowsGraph.getNodeFlows().size();
                }
            }
            for (Bucket b : new Bucket[]{bucket, total}) {
                if (parsed[0] + analyzed[0] + flows > 0) {
                    b.methods++;
                }
                b.parsedGraphs += parsed[0];
                b.parsedBytes += parsed[1];
                b.analyzedGraphs += analyzed[0];
                b.analyzedBytes += analyzed[1];
                b.flows += flows;
                b.nodeFlows += nodeFlows;
            }
        }

        out.println("Analysis graph memory (shallow estimate, 4-byte references)");
        out.printf("  Live heap after full GC:      %,15d bytes (%.2f GiB)%n", liveHeap, gib(liveHeap));
        out.printf("  Parsed graphs:   %,9d graphs %,15d bytes (%.2f GiB)%n", total.parsedGraphs, total.parsedBytes, gib(total.parsedBytes));
        out.printf("  Analyzed graphs: %,9d graphs %,15d bytes (%.2f GiB)%n", total.analyzedGraphs, total.analyzedBytes, gib(total.analyzedBytes));
        out.printf("  Graphs together: %,15d bytes (%.1f%% of live heap)%n", total.graphBytes(), 100.0 * total.graphBytes() / liveHeap);
        out.printf("    of which encoding byte[]:   %,15d bytes%n", encodingBytes);
        out.printf("    of which decode caches:     %,15d bytes%n", decodeCacheBytes);
        out.printf("    references to objects:      %,15d (%,d distinct objects)%n", objectRefs, seenObjects.size());
        out.printf("  Type flows: %,d (node flow entries: %,d) in %,d methods with graphs or flows%n", total.flows, total.nodeFlows, total.methods);

        out.println("  Distinct objects referenced by graphs, by class (top 15):");
        List<Map.Entry<String, long[]>> classes = new ArrayList<>(objectClasses.entrySet());
        classes.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        for (Map.Entry<String, long[]> e : classes.subList(0, Math.min(15, classes.size()))) {
            out.printf("    %,12d  %s%n", e.getValue()[0], e.getKey());
        }

        out.println("  By package of the declaring class (top 20 by graph bytes):");
        out.printf("    %-28s %9s %15s %15s %13s%n", "package", "methods", "parsed bytes", "analyzed bytes", "type flows");
        List<Map.Entry<String, Bucket>> sorted = new ArrayList<>(buckets.entrySet());
        sorted.sort((a, b) -> Long.compare(b.getValue().graphBytes(), a.getValue().graphBytes()));
        for (Map.Entry<String, Bucket> e : sorted.subList(0, Math.min(20, sorted.size()))) {
            Bucket b = e.getValue();
            out.printf("    %-28s %,9d %,15d %,15d %,13d%n", e.getKey(), b.methods, b.parsedBytes, b.analyzedBytes, b.flows);
        }
        out.flush();
    }

    private static void countGraphInternals(EncodedGraph graph, long[] extra, Map<Object, Boolean> seenObjects, Map<String, long[]> objectClasses) {
        int cached = graph.getNodeStartOffsetsCacheLength();
        if (cached >= 0) {
            extra[0] += arrayBytes(cached, 4);
        }
        extra[1] += arrayBytes(graph.getEncoding().length, 1);
        for (int i = 0; i < graph.getNumObjects(); i++) {
            Object o = graph.getObject(i);
            if (o == null) {
                continue;
            }
            extra[2]++;
            if (seenObjects.put(o, Boolean.TRUE) == null) {
                objectClasses.computeIfAbsent(o.getClass().getName(), k -> new long[1])[0]++;
            }
        }
    }

    private static double gib(long bytes) {
        return bytes / (1024.0 * 1024.0 * 1024.0);
    }
}
