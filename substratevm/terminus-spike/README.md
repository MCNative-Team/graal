# Terminus spike: points-to analysis in a native image

Scratch tooling for compiling the standalone points-to analyzer into a native image, with a Crema-backed `VMAccess` (`src/cremavmaccess`).
The scripts still use the absolute paths of the session they were written in.

- `compile.sh` compiles `src` into `classes`.
- `build.sh` builds the `analyzer` image.
- `cycle.sh` rebuilds and analyzes the `Hello` target.
- `hotspot.sh` runs the same analysis on HotSpot, as the baseline.
