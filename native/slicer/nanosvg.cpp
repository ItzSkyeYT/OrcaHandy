// SPDX-License-Identifier: AGPL-3.0-or-later
// libslic3r parses SVGs with nanosvg (SVG import, embossed shapes), but OrcaSlicer compiles the
// nanosvg implementation in its GUI (BitmapCache.cpp), which this engine leaves out. Same fix as
// OrcaMicro's native/bridge/nanosvg.cpp.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#define NANOSVG_IMPLEMENTATION
#include "nanosvg/nanosvg.h"
