# native-image-crema: a native image builder as a plug-in

`native-image-crema` takes the arguments of `native-image`, but runs a builder that is itself a
native image. It starts faster and can work with much less memory. It sits next to a GraalVM
installation and does not change it.

This is an experiment. Read [Limits](#limits) before you rely on it.

## Use it

You need Linux x86-64 or Windows x64, Python 3.11 or later, a C toolchain (GCC on Linux, Visual
Studio 2022 with the C++ tools on Windows), and a GraalVM with the same Java version as the plug-in
(the last line of `graalvm.txt`). A plug-in runs only on the platform it was built on.

```shell
export GRAALVM_HOME=/path/to/graalvm
/path/to/plugin/native-image-crema -J-Xmx1g -cp classes Hello
./hello
```

On Windows, run `native-image-crema.cmd` from a "x64 Native Tools Command Prompt for VS 2022", as
for `native-image`:

```shell
set GRAALVM_HOME=C:\path\to\graalvm
C:\path\to\plugin\native-image-crema.cmd -J-Xmx1g -cp classes Hello
hello.exe
```

The Windows plug-in uses the Serial GC: the instructions for the G1 library below cover Linux only.

With the Serial GC, the builder ignores `-J-XX:GCTimeRatio` (a G1 option) and other `-XX` options it does not
have: the plug-in lists the builder's options in `bin/tnbuilder.flags`.

Without options, the builder gets the same memory limit as with `native-image`: the amount shown under
"Build resources" in the build output. The builder uses G1, which grows its heap to spend at most
about 10% of the time in garbage collection (`-XX:GCTimeRatio=9`), not up to the limit. To use less
memory:

- `-J-Xmx1g` sets a fixed limit. The build fails with an `OutOfMemoryError` if it is too low.
- `-J-XX:GCTimeRatio=1` lets the garbage collector use up to 50% of the time, so G1 keeps the heap smaller.

For a program with 19,900 methods (one run each):

| Options | Time | Peak RSS |
|---|---|---|
| none | 30.6 s | 3,447 MiB |
| `-J-XX:GCTimeRatio=4` | 30.6 s | 3,167 MiB |
| `-J-XX:GCTimeRatio=1` | 34.8 s | 2,225 MiB |
| `-J-Xmx1g` | 35.6 s | 1,500 MiB |

The `@ … GiB` values after each step of the build output show the Java heap in use at the end of
that step, not the memory of the process. The process also holds the builder's own image (about
330 MiB), native memory of the garbage collector, and heap that G1 has reserved but does not use.
"Peak RSS" at the end of the build output shows the actual maximum. The number of garbage collections
in that line is always 0, because G1 in Native Image does not report it yet.
1 GiB was enough for the programs in the table below, and 600 MiB for HelloWorld.

To use it in Maven or Gradle, or anywhere else that expects `native-image`, point that tool to the
script. This has not been tested.

| Environment variable | Effect |
|---|---|
| `GRAALVM_HOME` | The GraalVM to use. Default: the one the plug-in was packaged from. |
| `NATIVE_IMAGE_CREMA_FALLBACK=1` | Run the normal `native-image` if the Java version does not match, instead of stopping. It does not retry failed builds. |
| `NATIVE_IMAGE_CREMA_ANY_GRAALVM=1` | Skip the version check. |
| `NATIVE_IMAGE_CREMA_VERBOSE=1` | Print the command of the native builder. |
| `NATIVE_IMAGE_CREMA_BUILDER_OPTIONS` | Extra options for the native builder process, such as `-XX:+PrintGC` or `-Xlog:gc`. They are passed unchanged; `-J` options other than heap size are dropped. The builder gets half the CPU threads, up to 8, for its JIT compiler; `-XX:JITCompilerThreadCount=<n>` here changes that. |

### With an Oracle GraalVM

It works with an unmodified Oracle GraalVM early access build (tested: 25.7.0-dev+0.1). It
only uses that GraalVM to process the arguments. The builder, its compiler, the runtime of the image
and the JDK classes come from the plug-in, that is, from the open-source GraalVM. So Oracle-only features such as PGO are **not**
available, and programs get the optimizations of the Community Edition.

Do not package a plug-in from an Oracle GraalVM. Packaging rewrites the builder's class files, and
the license (GFTC) covers only the unmodified program. This is a reading of the license, not legal
advice.

## What works

Tested on 2026-12-17, with the GraalVM that the plug-in was built from and with Oracle GraalVM
25.7.0-dev+0.1, unless noted:

- HelloWorld, HTTP server, virtual threads, parallel streams, regular expressions, formatting, SHA-256, files, dynamic proxies, time zones, `BigInteger`
- A program with its own `Feature`, `ImageSingletons` and `RuntimeReflection`. Application code that uses the Native Image API is adapted automatically, in a temporary copy.
- With Oracle GraalVM only: `-jar`, modules (`-p` and `-m`), `--add-exports`, `-Ob`, `--shared`, and `--gc=G1` if the plug-in was packaged with the G1 library
- A Minecraft server (about 210,000 reachable methods) with the reachability metadata of its project, `-O3` and `--gc=G1`. The program starts, and `--initSettings` writes the same `server.properties` as on Java. Charsets, locales and services match a build with Oracle's builder.

## Limits

- **Programs get the JDK of the plug-in, not the one of your GraalVM.** The plug-in contains the open-source JDK that the builder was compiled with (classes, static libraries and headers, in `jdk/`), because two builds of the same Java version can have different classes and libraries. With Oracle GraalVM, programs therefore contain GraalVM Community's JDK classes.
- **Programs cannot find the `ToolProvider` services of `jlink`, `jmod`, `jpackage`, `jdeps`, `javap` and `jnativescan`**, because the builder does not load their modules.
- **`-H:+RuntimeClassLoading` needs a larger heap.** A small program took 50 s with `-J-Xmx3g`. With `-J-Xmx1g` it took about 4 minutes, while other builds ran for part of that time.
- **Oracle-only options fail**, for example `--pgo-instrument`: `Could not find option 'ProfilingEnabled'`.
- **Not tested:** frameworks (Spring, Micronaut, Quarkus), Truffle languages, layered images, bundles, static images, and the tracing agent's configuration.
- Application jars that use the Native Image API are rewritten, including strings that contain names such as `org.graalvm.nativeimage`.

Stack traces show the builder's code with a `tn.` prefix, for example
`tn.org.graalvm.nativeimage.builder/tn.com.oracle.svm.core...`. System properties of the
Native Image API also carry it (`tn.org.graalvm.nativeimage.imagecode`).

If a build fails, run the same command with `native-image` to see whether the plug-in is the cause.

## Build and package it

You need this branch, `mx`, Python 3.11 or later, about 15 GiB of free memory and roughly 10 minutes.
The scripts are written in Python and run on Linux and on Windows (the `.sh` files call them). They
find the JDK in `TN_JAVA_HOME` (step 2) and `TN_OUTER_JAVA_HOME` (step 3), and mx in `MX` or on the
`PATH`. Without them, they use `~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64` and `~/mx/mx`.

```shell
cd graal/substratevm
export JDK=~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64
export W=~/native-builder-work            # a directory with a few GB of free space
mkdir -p $W/driver

# 1. Build the GraalVM that the plug-in is made from.
JAVA_HOME=$JDK mx build --build-logs=silent
export G=$(echo $PWD/../sdk/mxbuild/linux-amd64/GRAALVM_*/graalvm-*)
export G=$(realpath $G)

# 2. Relocate its builder under the "tn" prefix.
(cd $W/driver && $G/bin/native-image --verbose --dry-run -cp $OLDPWD/terminus-spike/targets/hello/classes Hello > dry.txt)
TN_JAVA_HOME=$G terminus-spike/shade/build-shaded.sh $G $W $W/driver/dry.txt

# 3. Compile the relocated builder into a native image (3-4 minutes).
terminus-spike/shade/build-native.sh $W -O2 --gc=G1 -H:CLibraryPath=$W/g1lib -J-Xmx12g

# 4. Collect everything into a plug-in directory.
terminus-spike/plugin/package.sh $G $W ~/native-image-crema $W/g1lib
```

Do not run `mx build` during step 3, because it replaces files that step 3 reads.

On Windows, run the same steps in a "x64 Native Tools Command Prompt for VS 2022" with
`python terminus-spike\shade\build_shaded.py`, `python terminus-spike\shade\build_native.py` and
`python terminus-spike\plugin\package.py` instead of the `.sh` files, without `--gc=G1` and
`-H:CLibraryPath`. The GraalVM is in `sdk\mxbuild\windows-amd64`, or ask `mx graalvm-home`. The outer
build in step 3 needs about 14 GB of memory, including page file. The workflow
`.github/workflows/native-image-crema.yml` builds and tests the plug-in on both platforms.

### The G1 library

The Community Edition has no G1 library. It must match `G1Library.VERSION` in
`com.oracle.svm.core.g1`. Version 250700 is on the branch `chaeubl/GR-77360` of
[labs-openjdk](https://github.com/graalvm/labs-openjdk) (tested: `0ed1cbc2780`). Build it before
step 3:

```shell
git clone -b chaeubl/GR-77360 https://github.com/graalvm/labs-openjdk
cd labs-openjdk
JAVA_HOME=$JDK SVM_GC_TARGETS=build_product_cr_a mx build
cp -r mxbuild/linux-amd64/SVM_G1GC/linux-amd64 $W/g1lib
```

To build without it, leave out `--gc=G1` and `-H:CLibraryPath` in step 3 and the last argument in
step 4. The builder then uses the Serial GC, which needs a little less memory but takes about twice
as long.

## Measurements

One run each, on a machine with 22 threads. Oracle GraalVM has more optimizations than the plug-in's
builder, so part of the difference is work that the plug-in does not do.

The measurements on Oracle's JDK were made before the plug-in had its own JDK.

| Program | Builder | Time | Peak memory | CPU time |
|---|---|---|---|---|
| HelloWorld | Plug-in on Oracle's JDK, `-Xmx1g` | 14.0 s | 1,343 MiB | 141 s |
| HelloWorld | Oracle GraalVM, default heap | 25.1 s | 1,864 MiB | 376 s |
| Larger JDK program (19,900 methods) | Plug-in on Oracle's JDK, `-Xmx1g` | 17.7 s | 1,414 MiB | 185 s |
| Larger JDK program | Oracle GraalVM, default heap | 31.8 s | 2,154 MiB | 483 s |
| Larger JDK program | Oracle GraalVM, `-Xmx1g` | 32.5 s | 1,975 MiB | 496 s |

## How it works

1. `native-image-crema` runs the GraalVM's own `native-image --verbose --dry-run`, which resolves all arguments and prints the Java command of the builder.
2. It turns that command into one for `bin/tnbuilder`, the native builder: JVM options are dropped except the heap size, names of builder classes get the `tn` prefix, and paths of the GraalVM's builder jars and C libraries point to the plug-in's copies. The builder arguments and long path lists go into temporary files (`--image-args-file=` and `-Dtncrema.properties=`), because Windows limits command lines to 32,767 characters.
3. The native builder reads the JDK's classes from its own copy in `jdk/`, loads the application with Crema, and writes the image.

| In the plug-in | Content |
|---|---|
| `native-image-crema` | The launcher (a Python script; `native-image-crema.cmd` runs it on Windows) |
| `bin/tnbuilder` | The native builder |
| `jars`, `guestjars`, `generated` | Class files of the relocated builder, which it analyzes as part of each image |
| `clibraries` | C libraries and headers that match the builder |
| `jdk/` | The open-source JDK for the programs that are built, with its license files in `jdk/legal` |
| `graalvm.txt` | The GraalVM it was packaged from, its checksum and its Java version |
