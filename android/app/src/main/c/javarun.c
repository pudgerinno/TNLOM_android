// A minimal `java` for Android, the way PojavLauncher starts the JVM: load libjli and call
// JLI_Launch. Built as an executable named libjavarun.so so Android unpacks it next to the
// app's libraries, the one place an app may run programs from. LD_LIBRARY_PATH names the JRE.
#include <dlfcn.h>
#include <stdio.h>

typedef int (*jli_launch)(int, char **, int, const char **, int, const char **, const char *,
                          const char *, const char *, const char *, unsigned char, unsigned char,
                          unsigned char, int);

int main(int argc, char **argv) {
    void *jli = dlopen("libjli.so", RTLD_NOW | RTLD_GLOBAL);
    if (!jli) {
        fprintf(stderr, "javarun: %s\n", dlerror());
        return 126;
    }
    jli_launch launch = (jli_launch)dlsym(jli, "JLI_Launch");
    if (!launch) {
        fprintf(stderr, "javarun: %s\n", dlerror());
        return 126;
    }
    return launch(argc, argv, 0, NULL, 0, NULL, "25", "25", "java", "openjdk", 0, 1, 0, 0);
}
