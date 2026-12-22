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
package com.oracle.svm.core.windows;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.shared.util.SubstrateUtil;

@TargetClass(className = "sun.nio.fs.WindowsPath")
final class Target_sun_nio_fs_WindowsPath_RealPath {

    @Substitute
    Target_sun_nio_fs_WindowsPath_RealPath toRealPath(LinkOption... options) throws IOException {
        String realPath;
        try {
            realPath = Target_sun_nio_fs_WindowsLinkSupport_RealPath.getRealPath(this, Target_sun_nio_fs_Util_RealPath.followLinks(options));
        } catch (AccessDeniedException e) {
            Path absolute = SubstrateUtil.cast(this, Path.class).toAbsolutePath().normalize();
            if (!Files.exists(absolute, options)) {
                throw e;
            }
            realPath = absolute.toString();
        }
        return createFromNormalizedPath(getFileSystem(), realPath);
    }

    @Alias
    native Target_sun_nio_fs_WindowsFileSystem_RealPath getFileSystem();

    @Alias
    static native Target_sun_nio_fs_WindowsPath_RealPath createFromNormalizedPath(Target_sun_nio_fs_WindowsFileSystem_RealPath fs, String path);
}

@TargetClass(className = "sun.nio.fs.WindowsFileSystem")
final class Target_sun_nio_fs_WindowsFileSystem_RealPath {
}

@TargetClass(className = "sun.nio.fs.WindowsLinkSupport")
final class Target_sun_nio_fs_WindowsLinkSupport_RealPath {

    @Alias
    static native String getRealPath(Target_sun_nio_fs_WindowsPath_RealPath input, boolean resolveLinks) throws IOException;
}

@TargetClass(className = "sun.nio.fs.Util")
final class Target_sun_nio_fs_Util_RealPath {

    @Alias
    static native boolean followLinks(LinkOption... options);
}

public final class WindowsPathSubstitutions {
}
