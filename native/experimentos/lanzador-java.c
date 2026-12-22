// Lanzador mínimo de la JVM: va en jniLibs (lo único ejecutable con targetSdk >= 29) y abre libjvm.so
// desde la carpeta de datos. Uso: libjslauncher.so <jre> <opciones JVM...> -- <Clase/Principal> [args...]
#include <dlfcn.h>
#include <jni.h>
#include <malloc.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static int ac; static char **av; static int rc = 1;
static void *run(void *unused) {
    char path[1024]; snprintf(path, sizeof path, "%s/lib/server/libjvm.so", av[1]);
    void *h = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
    if (!h) { fprintf(stderr, "dlopen: %s\n", dlerror()); return NULL; }
    jint (*create)(JavaVM **, void **, void *) = dlsym(h, "JNI_CreateJavaVM");
    JavaVMOption opt[64]; int n = 0, i = 2;
    for (; i < ac && strcmp(av[i], "--"); i++) { opt[n].optionString = av[i]; opt[n++].extraInfo = NULL; }
    JavaVMInitArgs a = {0x00150000, n, opt, JNI_FALSE}; JavaVM *vm; JNIEnv *e;
    jint r = create(&vm, (void **)&e, &a);
    if (r != JNI_OK) { fprintf(stderr, "JNI_CreateJavaVM: %d\n", r); return NULL; }
    jclass c = (*e)->FindClass(e, av[i + 1]);
    if (!c) { (*e)->ExceptionDescribe(e); return NULL; }
    jmethodID m = (*e)->GetStaticMethodID(e, c, "main", "([Ljava/lang/String;)V");
    jobjectArray args = (*e)->NewObjectArray(e, ac - i - 2, (*e)->FindClass(e, "java/lang/String"), NULL);
    for (int k = i + 2; k < ac; k++) (*e)->SetObjectArrayElement(e, args, k - i - 2, (*e)->NewStringUTF(e, av[k]));
    (*e)->CallStaticVoidMethod(e, c, m, args);
    if ((*e)->ExceptionCheck(e)) (*e)->ExceptionDescribe(e); else rc = 0;
    (*vm)->DestroyJavaVM(vm); return NULL;
}
int main(int argc, char **argv) {
    ac = argc; av = argv; setvbuf(stdout, NULL, _IOLBF, 0);
#ifdef M_BIONIC_SET_HEAP_TAGGING_LEVEL
    mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, 0); // HotSpot no tolera punteros etiquetados (Android 11+)
#endif
    pthread_attr_t at; pthread_attr_init(&at); pthread_attr_setstacksize(&at, 8 << 20);
    pthread_t t; pthread_create(&t, &at, run, NULL); pthread_join(t, NULL); return rc;
}
