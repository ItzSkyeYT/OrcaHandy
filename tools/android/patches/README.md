# Patches for the Android build of qemu-x86_64

Used by `tools/android/build_qemu_user.sh`, applied in this order:
`termux/<package>/*.patch`, then `orca-mobile/<package>/*.patch`.

## termux/

Copied unchanged from
[termux-packages](https://github.com/termux/termux-packages) at commit
`d1cb770cddc7b26bbd70b4e75dae603b50c49ed3` (6 December 2026):

| Folder | Source in termux-packages |
| --- | --- |
| `qemu/` | `packages/qemu-system-x86-64-headless/*.patch` (QEMU 11.1.4) |
| `setjmp-aarch64/` | `packages/qemu-system-x86-64-headless/setjmp-aarch64/` |
| `glib/` | `packages/glib/*.patch` (glib 2.90.2), without the GObject-introspection and test patches |

termux-packages licenses each package's patches under that package's own
license: QEMU's are GPL-2.0, glib's are LGPL-2.1-or-later. The `setjmp.S` and
`private-*.h` files come from Android's Bionic (BSD-style license, see their
headers).

## orca-mobile/

Our own, on top of Termux's:

| Patch | Why |
| --- | --- |
| `glib/0001-restore-proxy-libintl-fallback.patch` | Termux's `meson.build.patch` removes glib's fallback to the bundled proxy-libintl, because Termux ships its own libintl. Without it glib cannot build against the plain NDK. This restores glib's original block. |
| `qemu/0001-rename-host-ipc-wrappers-for-bionic.patch` | At API 28, Bionic already declares `msgctl`, `msgget` and `setdomainname`, which clash with QEMU's own static syscall wrappers (Termux builds for API 24, where they do not exist). The wrappers get their own names; the syscall numbers are unchanged. |
