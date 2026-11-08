/*
 * Copyright (c) 2025, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.hostvmaccess;

import java.io.File;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.vmaccess.ModuleSupport;
import jdk.graal.compiler.vmaccess.VMAccess;

public class HostVMAccessBuilder implements VMAccess.Builder {
    private final boolean isolated;
    private List<String> classpath = List.of();
    private List<String> modulepath = List.of();
    private List<String> addModules = new ArrayList<>();
    private boolean enableAssertions;
    private final Map<String, String> systemProperties = new LinkedHashMap<>();
    private static final String ADD_EXPORTS = "java.AddExports=";
    private static final String ADD_OPENS = "java.AddOpens=";
    private final List<String> guestModuleOptions = new ArrayList<>();

    public interface NativeHost {
        Providers createProviders(ClassLoader appClassLoader);

        boolean owns(Object jvmciObject);

        ClassLoader guestParentClassLoader();
    }

    private static volatile NativeHost nativeHost;

    public static void setNativeHost(NativeHost host) {
        nativeHost = host;
    }

    static NativeHost nativeHost() {
        return nativeHost;
    }

    public HostVMAccessBuilder() {
        this(false);
    }

    protected HostVMAccessBuilder(boolean isolated) {
        this.isolated = isolated;
    }

    @Override
    public String getVMAccessName() {
        return isolated ? IsolatedHostVMAccessBuilder.NAME : "host";
    }

    @Override
    public boolean isFullyIsolated() {
        return isolated;
    }

    @Override
    public VMAccess.Builder classPath(List<String> paths) {
        this.classpath = paths;
        return this;
    }

    @Override
    public VMAccess.Builder modulePath(List<String> paths) {
        this.modulepath = paths;
        return this;
    }

    @Override
    public VMAccess.Builder addModules(List<String> modules) {
        this.addModules.addAll(modules);
        return this;
    }

    @Override
    public VMAccess.Builder addModule(String module) {
        this.addModules.add(module);
        return this;
    }

    @Override
    public VMAccess.Builder enableAssertions(boolean assertionStatus) {
        this.enableAssertions = assertionStatus;
        return this;
    }

    @Override
    public VMAccess.Builder enableSystemAssertions(boolean assertionStatus) {
        // ignored
        return this;
    }

    @Override
    public VMAccess.Builder systemProperty(String name, String value) {
        systemProperties.put(name, value);
        return this;
    }

    @Override
    public VMAccess.Builder vmOption(String option) {
        if (isolated && (option.startsWith(ADD_EXPORTS) || option.startsWith(ADD_OPENS))) {
            guestModuleOptions.add(option);
        }
        return this;
    }

    @Override
    public VMAccess build() {
        ModuleAccess.ensureModuleAccess();
        List<Path> classPath = new ArrayList<>(classpath.stream().map(Path::of).toList());
        ModuleFinder upgradeAndSystemModuleFinder = createUpgradeAndSystemModuleFinder();
        List<Path> modulePathEntries = new ArrayList<>();
        Set<String> classPathModules = new LinkedHashSet<>();
        for (String entry : modulepath) {
            Path path = Path.of(entry);
            if (isolated && ModuleFinder.of(path).findAll().stream().anyMatch(ref -> ref.descriptor().isAutomatic())) {
                classPath.add(path);
                ModuleFinder.of(path).findAll().forEach(ref -> classPathModules.add(ref.descriptor().name()));
            } else {
                modulePathEntries.add(path);
            }
        }
        Path[] modulePath = modulePathEntries.toArray(Path[]::new);
        ModuleFinder modulePathsFinder = ModuleFinder.of(modulePath);
        if (isolated) {
            ModuleFinder system = ModuleFinder.ofSystem();
            ModuleFinder graalVMSystemModules = new ModuleFinder() {
                @Override
                public Optional<ModuleReference> find(String name) {
                    return isSharedWithIsolatedGuest(name) ? Optional.empty() : system.find(name);
                }

                @Override
                public Set<ModuleReference> findAll() {
                    return system.findAll().stream().filter(ref -> !isSharedWithIsolatedGuest(ref.descriptor().name())).collect(Collectors.toSet());
                }
            };
            modulePathsFinder = ModuleFinder.compose(modulePathsFinder, graalVMSystemModules);
        }
        Set<String> moduleNames = ModuleFinder.of(modulePath).findAll().stream() //
                        .map(moduleReference -> moduleReference.descriptor().name()) //
                        .collect(Collectors.toCollection(HashSet::new));
        moduleNames.addAll(addModules);
        moduleNames.removeAll(classPathModules);
        Configuration configuration = ModuleLayer.boot().configuration().resolve(modulePathsFinder, upgradeAndSystemModuleFinder, moduleNames);

        HostVMAccessClassLoader classLoader = new HostVMAccessClassLoader(classPath, configuration,
                        isolated ? new SharedJDKClassLoader() : nativeHost != null ? nativeHost.guestParentClassLoader() : ClassLoader.getSystemClassLoader(), isolated);
        classLoader.setDefaultAssertionStatus(enableAssertions);
        if (isolated) {
            ModuleLayer guestLayer = ModuleLayer.defineModules(configuration, List.of(ModuleLayer.boot()), name -> classLoader).layer();
            Function<String, Module> guestModule = name -> guestLayer.findModule(name).orElse(classLoader.getUnnamedModule());
            Set<String> guestModules = new LinkedHashSet<>(classPathModules);
            configuration.modules().forEach(m -> guestModules.add(m.name()));
            mirrorQualifiedExports(guestModule, guestModules);
            applyGuestModuleOptions(guestModule);
        }
        return new HostVMAccess(classLoader, isolated);
    }

    private static final class SharedJDKClassLoader extends ClassLoader {
        static {
            ClassLoader.registerAsParallelCapable();
        }

        SharedJDKClassLoader() {
            super("isolated-guest-jdk", null);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Class<?> c = Class.forName(name, false, ClassLoader.getPlatformClassLoader());
            Module module = c.getModule();
            if (!module.isNamed() || !isSharedWithIsolatedGuest(module.getName())) {
                throw new ClassNotFoundException(name);
            }
            return c;
        }

        @Override
        public java.net.URL getResource(String name) {
            return ClassLoader.getPlatformClassLoader().getResource(name);
        }
    }

    static boolean isSharedWithIsolatedGuest(String moduleName) {
        return moduleName.startsWith("java.") || (moduleName.startsWith("jdk.") && !moduleName.startsWith("jdk.graal."));
    }

    private static void mirrorQualifiedExports(Function<String, Module> guestModule, Set<String> guestModules) {
        for (Module source : ModuleLayer.boot().modules()) {
            ModuleDescriptor descriptor = source.getDescriptor();
            if (descriptor == null || guestModules.contains(source.getName())) {
                continue;
            }
            for (ModuleDescriptor.Exports export : descriptor.exports()) {
                if (export.isQualified()) {
                    export.targets().stream().filter(guestModules::contains).forEach(target -> ModuleSupport.addExports(guestModule.apply(target), source, export.source()));
                }
            }
            for (ModuleDescriptor.Opens open : descriptor.opens()) {
                if (open.isQualified()) {
                    open.targets().stream().filter(guestModules::contains).forEach(target -> ModuleSupport.addOpens(guestModule.apply(target), source, open.source()));
                }
            }
        }
    }

    private void applyGuestModuleOptions(Function<String, Module> guestModule) {
        for (String option : guestModuleOptions) {
            boolean opens = option.startsWith(ADD_OPENS);
            String value = option.substring(opens ? ADD_OPENS.length() : ADD_EXPORTS.length());
            for (String entry : value.split(File.pathSeparator)) {
                int slash = entry.indexOf('/');
                int equals = entry.indexOf('=');
                if (slash <= 0 || equals <= slash) {
                    continue;
                }
                ModuleLayer.boot().findModule(entry.substring(0, slash)).ifPresent(source -> {
                    String packageName = entry.substring(slash + 1, equals);
                    for (String targetName : entry.substring(equals + 1).split(",")) {
                        Module target = guestModule.apply(targetName);
                        if (opens) {
                            ModuleSupport.addOpens(target, source, packageName);
                        } else {
                            ModuleSupport.addExports(target, source, packageName);
                        }
                    }
                });
            }
        }
    }

    private ModuleFinder createUpgradeAndSystemModuleFinder() {
        ModuleFinder finder = ModuleFinder.ofSystem();
        ModuleFinder upgradeModulePath = finderFor("jdk.module.upgrade.path");
        if (upgradeModulePath != null) {
            finder = ModuleFinder.compose(upgradeModulePath, finder);
        }
        return finder;
    }

    private ModuleFinder finderFor(String prop) {
        String s = systemProperties.get(prop);
        if (s == null || s.isEmpty()) {
            return null;
        } else {
            String[] dirs = s.split(File.pathSeparator);
            Path[] paths = new Path[dirs.length];
            int i = 0;
            for (String dir : dirs) {
                paths[i++] = Path.of(dir);
            }
            return ModuleFinder.of(paths);
        }
    }

    private static final class ModuleAccess {
        static {
            Module module = ModuleAccess.class.getModule();
            ModuleSupport.addExports(module, "java.base",
                            "jdk.internal.access",
                            "jdk.internal.loader",
                            "jdk.internal.misc",
                            "jdk.internal.module");
            ModuleSupport.addExports(module, "jdk.internal.vm.ci",
                            "jdk.vm.ci.meta",
                            "jdk.vm.ci.meta.annotation",
                            "jdk.vm.ci.runtime");
            ModuleSupport.addExports(module, "jdk.graal.compiler",
                            "jdk.graal.compiler.api.replacements",
                            "jdk.graal.compiler.api.runtime",
                            "jdk.graal.compiler.annotation",
                            "jdk.graal.compiler.core.target",
                            "jdk.graal.compiler.phases.util",
                            "jdk.graal.compiler.runtime");
        }

        static void ensureModuleAccess() {
        }
    }
}
