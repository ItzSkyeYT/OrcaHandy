// SPDX-License-Identifier: AGPL-3.0-or-later
// The engine's memory from TBB's allocator instead of Android's: the app loads it ahead of libc (LD_PRELOAD, SlicerEngine.kt).
// build_engine.sh builds it, stage_slicer.sh stages it. What something else allocated still goes back to where it came from.
#include <dlfcn.h>
#include <errno.h>
#include <stddef.h>
#include <string.h>
extern void *scalable_malloc(size_t);
extern void *scalable_calloc(size_t, size_t);
extern void *scalable_aligned_malloc(size_t, size_t);
extern int scalable_posix_memalign(void **, size_t, size_t);
extern void __TBB_malloc_safer_free(void *, void (*)(void *));
extern void *__TBB_malloc_safer_realloc(void *, size_t, void *);
extern size_t __TBB_malloc_safer_msize(void *, size_t (*)(void *));
static void (*real_free)(void *);
static void *(*real_realloc)(void *, size_t);
static size_t (*real_size)(void *);
__attribute__((constructor)) static void find(void) {
    real_free = (void (*)(void *))dlsym(RTLD_NEXT, "free");
    real_realloc = (void *(*)(void *, size_t))dlsym(RTLD_NEXT, "realloc");
    real_size = (size_t (*)(void *))dlsym(RTLD_NEXT, "malloc_usable_size");
}
#define API __attribute__((visibility("default")))
API void *malloc(size_t n) { return scalable_malloc(n); }
API void *calloc(size_t a, size_t b) { return scalable_calloc(a, b); }
API void free(void *p) { if (p) __TBB_malloc_safer_free(p, real_free); }
API void *realloc(void *p, size_t n) {
    if (!p) return scalable_malloc(n);
    return __TBB_malloc_safer_realloc(p, n, (void *)real_realloc);
}
API int posix_memalign(void **out, size_t align, size_t n) { return scalable_posix_memalign(out, align, n); }
API void *memalign(size_t align, size_t n) { return scalable_aligned_malloc(n, align < sizeof(void *) ? sizeof(void *) : align); }
API void *aligned_alloc(size_t align, size_t n) { return memalign(align, n); }
API size_t malloc_usable_size(const void *p) { return p ? __TBB_malloc_safer_msize((void *)p, real_size) : 0; }
