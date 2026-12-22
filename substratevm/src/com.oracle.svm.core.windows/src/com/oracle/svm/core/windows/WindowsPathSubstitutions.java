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
import java.nio.file.AccessMode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.annotate.TargetElement;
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
    native String getPathForWin32Calls() throws Exception;

    @Alias
    native String getPathForExceptionMessage();

    @Alias
    static native Target_sun_nio_fs_WindowsPath_RealPath toWindowsPath(Path path);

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

@TargetClass(className = "sun.nio.fs.WindowsFileSystemProvider")
final class Target_sun_nio_fs_WindowsFileSystemProvider_Access {

    @Substitute
    public void checkAccess(Path obj, AccessMode... modes) throws IOException {
        Target_sun_nio_fs_WindowsPath_RealPath file = Target_sun_nio_fs_WindowsPath_RealPath.toWindowsPath(obj);
        boolean r = false;
        boolean w = false;
        boolean x = false;
        for (AccessMode mode : modes) {
            switch (mode) {
                case READ -> r = true;
                case WRITE -> w = true;
                case EXECUTE -> x = true;
            }
        }
        if (!(r || w || x)) {
            try {
                Target_sun_nio_fs_WindowsFileAttributes_Access.get(file, true);
                return;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                SubstrateUtil.cast(e, Target_sun_nio_fs_WindowsException_Access.class).rethrowAsIOException(file);
                return;
            }
        }
        if (!w && !x) {
            checkReadAccess(file);
            return;
        }
        int mask = 0;
        if (r) {
            mask |= WindowsPathSubstitutions.FILE_READ_DATA;
        }
        if (w) {
            mask |= WindowsPathSubstitutions.FILE_WRITE_DATA;
        }
        if (x) {
            mask |= WindowsPathSubstitutions.FILE_EXECUTE;
        }
        if (!hasDesiredAccess(file, mask)) {
            throw new AccessDeniedException(file.getPathForExceptionMessage(), null, "Permissions does not allow requested access");
        }
    }

    @Alias
    private native void checkReadAccess(Target_sun_nio_fs_WindowsPath_RealPath file) throws IOException;

    @Substitute
    private static boolean hasDesiredAccess(Target_sun_nio_fs_WindowsPath_RealPath file, int rights) throws IOException {
        try {
            long handle = Target_sun_nio_fs_WindowsNativeDispatcher_Access.createFile(file.getPathForWin32Calls(), rights,
                            WindowsPathSubstitutions.FILE_SHARE_READ | WindowsPathSubstitutions.FILE_SHARE_WRITE | WindowsPathSubstitutions.FILE_SHARE_DELETE,
                            WindowsPathSubstitutions.OPEN_EXISTING, WindowsPathSubstitutions.FILE_FLAG_BACKUP_SEMANTICS);
            Target_sun_nio_fs_WindowsNativeDispatcher_Access.closeHandle(handle);
            return true;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            Target_sun_nio_fs_WindowsException_Access error = SubstrateUtil.cast(e, Target_sun_nio_fs_WindowsException_Access.class);
            int code = error.lastError();
            if (code == WindowsPathSubstitutions.ERROR_ACCESS_DENIED || code == WindowsPathSubstitutions.ERROR_WRITE_PROTECT) {
                return false;
            }
            if (code == WindowsPathSubstitutions.ERROR_SHARING_VIOLATION) {
                return true;
            }
            error.rethrowAsIOException(file);
            return false;
        }
    }
}

@TargetClass(className = "sun.nio.fs.WindowsNativeDispatcher")
final class Target_sun_nio_fs_WindowsNativeDispatcher_Access {

    @Alias
    @TargetElement(name = "CreateFile")
    static native long createFile(String path, int dwDesiredAccess, int dwShareMode, int dwCreationDisposition, int dwFlagsAndAttributes) throws Exception;

    @Alias
    @TargetElement(name = "CloseHandle")
    static native void closeHandle(long handle);
}

@TargetClass(className = "sun.nio.fs.WindowsFileAttributes")
final class Target_sun_nio_fs_WindowsFileAttributes_Access {

    @Alias
    static native Target_sun_nio_fs_WindowsFileAttributes_Access get(Target_sun_nio_fs_WindowsPath_RealPath path, boolean followLinks) throws Exception;
}

@TargetClass(className = "sun.nio.fs.WindowsException")
final class Target_sun_nio_fs_WindowsException_Access {

    @Alias
    native int lastError();

    @Alias
    native void rethrowAsIOException(Target_sun_nio_fs_WindowsPath_RealPath file) throws IOException;
}

public final class WindowsPathSubstitutions {
    static final int FILE_READ_DATA = 0x0001;
    static final int FILE_WRITE_DATA = 0x0002;
    static final int FILE_EXECUTE = 0x0020;
    static final int FILE_SHARE_READ = 0x00000001;
    static final int FILE_SHARE_WRITE = 0x00000002;
    static final int FILE_SHARE_DELETE = 0x00000004;
    static final int OPEN_EXISTING = 3;
    static final int FILE_FLAG_BACKUP_SEMANTICS = 0x02000000;
    static final int ERROR_ACCESS_DENIED = 5;
    static final int ERROR_WRITE_PROTECT = 19;
    static final int ERROR_SHARING_VIOLATION = 32;

    private WindowsPathSubstitutions() {
    }
}
