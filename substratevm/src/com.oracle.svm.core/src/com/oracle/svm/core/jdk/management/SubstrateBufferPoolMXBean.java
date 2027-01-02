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
package com.oracle.svm.core.jdk.management;

import java.lang.management.BufferPoolMXBean;
import java.util.List;

import javax.management.ObjectName;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import jdk.internal.access.SharedSecrets;
import jdk.internal.misc.VM.BufferPool;
import sun.management.Util;
import sun.nio.ch.FileChannelImpl;

public abstract class SubstrateBufferPoolMXBean implements BufferPoolMXBean, VMManagementBean {
    private static final String OBJECT_NAME_PREFIX = "java.nio:type=BufferPool,name=";

    @Platforms(Platform.HOSTED_ONLY.class)
    private SubstrateBufferPoolMXBean() {
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public static List<BufferPoolMXBean> createAll() {
        return List.of(new DirectPool(), new MappedPool(), new SyncMappedPool());
    }

    protected abstract BufferPool getPool();

    @Override
    public String getName() {
        return getPool().getName();
    }

    @Override
    public long getCount() {
        return getPool().getCount();
    }

    @Override
    public long getTotalCapacity() {
        return getPool().getTotalCapacity();
    }

    @Override
    public long getMemoryUsed() {
        return getPool().getMemoryUsed();
    }

    @Override
    public ObjectName getObjectName() {
        return Util.newObjectName(OBJECT_NAME_PREFIX + getName());
    }

    private static final class DirectPool extends SubstrateBufferPoolMXBean {
        @Override
        protected BufferPool getPool() {
            return SharedSecrets.getJavaNioAccess().getDirectBufferPool();
        }
    }

    private static final class MappedPool extends SubstrateBufferPoolMXBean {
        @Override
        protected BufferPool getPool() {
            return FileChannelImpl.getMappedBufferPool();
        }
    }

    private static final class SyncMappedPool extends SubstrateBufferPoolMXBean {
        @Override
        protected BufferPool getPool() {
            return FileChannelImpl.getSyncMappedBufferPool();
        }
    }
}
