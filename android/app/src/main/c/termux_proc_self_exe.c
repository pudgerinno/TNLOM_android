/*
 * Android system-linker compatibility for Termux-packaged OpenJDK.
 *
 * When termux-exec starts an app-private ELF through linker64,
 * /proc/self/exe points to linker64 rather than the original ELF. OpenJDK's
 * Linux launcher reads /proc/self/exe to locate its own executable and may
 * then re-exec linker64 with the JVM flags as if they were an ELF path.
 *
 * termux-exec already exports the real path in TERMUX_EXEC__PROC_SELF_EXE.
 * Redirect only self-executable readlink queries to that value.
 */
#define _GNU_SOURCE

#include <fcntl.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <unistd.h>

static int is_self_exe_path(const char *path) {
    return path != NULL
        && (strcmp(path, "/proc/self/exe") == 0
            || strcmp(path, "/proc/thread-self/exe") == 0);
}

static ssize_t copy_real_executable_path(char *buffer, size_t buffer_size) {
    const char *path = getenv("TERMUX_EXEC__PROC_SELF_EXE");
    if (path == NULL || path[0] != '/') return -1;

    size_t length = strlen(path);
    if (length > buffer_size) length = buffer_size;
    if (length > 0) memcpy(buffer, path, length);
    return (ssize_t) length;
}

ssize_t readlink(const char *path, char *buffer, size_t buffer_size) {
    if (is_self_exe_path(path)) {
        ssize_t result = copy_real_executable_path(buffer, buffer_size);
        if (result >= 0) return result;
    }
    return (ssize_t) syscall(SYS_readlinkat, AT_FDCWD, path, buffer, buffer_size);
}

ssize_t readlinkat(int dirfd, const char *path, char *buffer, size_t buffer_size) {
    if (dirfd == AT_FDCWD && is_self_exe_path(path)) {
        ssize_t result = copy_real_executable_path(buffer, buffer_size);
        if (result >= 0) return result;
    }
    return (ssize_t) syscall(SYS_readlinkat, dirfd, path, buffer, buffer_size);
}
