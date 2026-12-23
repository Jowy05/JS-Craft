// Lanzador de Java. Android solo deja ejecutar lo que va dentro de la APK: este programa se instala como una biblioteca más,
// abre la libjvm.so descargada y llama al main de una clase.
//     libjscjava.so <carpeta de Java> [opciones de la JVM...] -- <paquete/Clase> [argumentos...]
// Sale con el código del programa (143 si lo paró SIGTERM). Si no llega a arrancar, sale con 70
// y el motivo por la salida de errores.
//
// Se para solo si muere quien lo lanzó: vigila el otro extremo de su entrada estándar. Con PR_SET_PDEATHSIG no valdría, porque
// Android lo dispara al acabar el hilo que creó el proceso, no la app.
#define _GNU_SOURCE
#include <android/api-level.h>
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <limits.h>
#include <malloc.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

enum { JNI_21 = 0x00150000, NO_ARRANCA = 70, ESPERA_CIERRE_S = 60, LIMPIEZA_MS = 30000 };

static int total;
static char **arg;

static void falla(const char *formato, ...) {
    va_list v;
    va_start(v, formato);
    fputs("jscjava: ", stderr);
    vfprintf(stderr, formato, v);
    fputc('\n', stderr);
    va_end(v);
    exit(NO_ARRANCA);
}

// Desde Android 11, malloc guarda una marca en la parte alta de cada puntero de 64 bits. Java no la respeta y Android lo cierra.
static void punteros_sin_marca(void) {
    if (mallopt(-204 /* M_BIONIC_SET_HEAP_TAGGING_LEVEL, desde Android 12 */, 0)) return;
    int ninguna = 0;
    _Bool (*interno)(int, void *, size_t) = (_Bool (*)(int, void *, size_t))dlsym(RTLD_DEFAULT, "android_mallopt");
    if (interno && android_get_device_api_level() == 30) interno(8 /* M_SET_HEAP_TAGGING_LEVEL en Android 11 */, &ninguna, sizeof ninguna);
}

// Las bibliotecas de este Java se piden unas a otras sin decir dónde están, y también la de C++, que Android no trae y va en la APK
// junto a este programa. Android solo lee LD_LIBRARY_PATH al empezar: se pone y se vuelve a empezar, una vez.
static void rutas_de_bibliotecas(void) {
    char yo[PATH_MAX], rutas[3 * PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", yo, sizeof yo - 1);
    if (n <= 0) falla("no se sabe dónde está instalado este programa: %s", strerror(errno));
    yo[n] = 0;
    snprintf(rutas, sizeof rutas, "%.*s:%s/lib:%s/lib/server", (int)(strrchr(yo, '/') - yo), yo, arg[1], arg[1]);
    const char *hay = getenv("LD_LIBRARY_PATH");
    if (hay && !strcmp(hay, rutas)) return;
    setenv("LD_LIBRARY_PATH", rutas, 1);
    execv(yo, arg);
    falla("no se puede ejecutar %s: %s", yo, strerror(errno));
}

static void *java(void *nada) {
    (void)nada;
    char ruta[PATH_MAX];
    snprintf(ruta, sizeof ruta, "%s/lib/server/libjvm.so", arg[1]);
    void *jvm = dlopen(ruta, RTLD_NOW | RTLD_GLOBAL);
    if (!jvm) {
        long pagina = sysconf(_SC_PAGESIZE);
        falla("no se puede abrir Java%s: %s", pagina > 4096 ? " (este móvil usa páginas de memoria de 16 KB)" : "", dlerror());
    }
    jint (*crear)(JavaVM **, void **, void *) = (jint (*)(JavaVM **, void **, void *))dlsym(jvm, "JNI_CreateJavaVM");
    if (!crear) falla("a esta libjvm.so le falta JNI_CreateJavaVM");

    int i = 2, opciones = 0;
    JavaVMOption *op = calloc(total + 1, sizeof *op);
    if (!op) falla("no hay memoria para las opciones");
    // Java no mira TMPDIR: usaría /tmp, que en Android no existe. Va la primera para que la pueda cambiar una opción de la orden.
    char temporal[PATH_MAX + 32];
    const char *tmp = getenv("TMPDIR");
    if (tmp && snprintf(temporal, sizeof temporal, "-Djava.io.tmpdir=%s", tmp) < (int)sizeof temporal) op[opciones++].optionString = temporal;
    while (i < total && strcmp(arg[i], "--")) op[opciones++].optionString = arg[i++];
    if (++i >= total) falla("falta «-- <paquete/Clase>» al final de las opciones");

    JavaVMInitArgs inicio = {JNI_21, opciones, op, JNI_FALSE};
    JavaVM *vm;
    JNIEnv *e;
    jint r = crear(&vm, (void **)&e, &inicio);
    if (r != JNI_OK) falla("Java no ha podido arrancar (%d)%s", r, r == JNI_ENOMEM ? ": no hay memoria libre suficiente" : "");
    free(op);

    jclass clase = (*e)->FindClass(e, arg[i]);
    jmethodID principal = clase ? (*e)->GetStaticMethodID(e, clase, "main", "([Ljava/lang/String;)V") : NULL;
    if (!principal) {
        (*e)->ExceptionDescribe(e);
        falla("no se encuentra el programa %s", arg[i]);
    }
    jobjectArray args = (*e)->NewObjectArray(e, total - i - 1, (*e)->FindClass(e, "java/lang/String"), NULL);
    for (int k = i + 1; args && k < total; k++) {
        jstring s = (*e)->NewStringUTF(e, arg[k]);
        (*e)->SetObjectArrayElement(e, args, k - i - 1, s);
        (*e)->DeleteLocalRef(e, s);
    }
    (*e)->CallStaticVoidMethod(e, clase, principal, args);
    int salida = (*e)->ExceptionCheck(e) ? 1 : 0;
    if (salida) (*e)->ExceptionDescribe(e);
    (*vm)->DestroyJavaVM(vm);  // Espera a que terminen los demás hilos del programa.
    exit(salida);
}

int main(int argc, char **argv) {
    total = argc;
    arg = argv;
    setvbuf(stdout, NULL, _IOLBF, 0);
    if (argc < 4) falla("uso: %s <carpeta de Java> [opciones de la JVM...] -- <paquete/Clase> [argumentos...]", argv[0]);
    rutas_de_bibliotecas();
    // Las señales que la app tenga bloqueadas o ignoradas las hereda este proceso. Sin SIGTERM no se guardaría el mundo al cerrar.
    sigset_t libres;
    sigemptyset(&libres);
    sigprocmask(SIG_SETMASK, &libres, NULL);
    signal(SIGTERM, SIG_DFL);
    punteros_sin_marca();

    pthread_attr_t hilo;
    pthread_t t;
    pthread_attr_init(&hilo);
    pthread_attr_setstacksize(&hilo, 8 << 20);
    int error = pthread_create(&t, &hilo, java, NULL);
    if (error) falla("no se puede crear el hilo de Java: %s", strerror(error));

    // Solo despierta si se cierra el otro extremo (POLLRDHUP es para cuando es un socket, como en adb): no lee la consola.
    struct pollfd entrada = {.fd = STDIN_FILENO, .events = POLLRDHUP};
    time_t cierre = 0;
    for (;;) {
        int r = poll(&entrada, 1, cierre ? 1000 : LIMPIEZA_MS);
        if (cierre) {
            if (time(NULL) - cierre > ESPERA_CIERRE_S) kill(getpid(), SIGKILL);
        } else if (r > 0) {
            if (entrada.revents & (POLLHUP | POLLRDHUP)) {
                fputs("jscjava: se ha cerrado la app; se guarda el mundo y se para\n", stderr);
                cierre = time(NULL);
                kill(getpid(), SIGTERM);
            }
            entrada.fd = -1;
        } else {
            mallopt(M_PURGE, 0);  // Java no devuelve al sistema la memoria nativa que le sobra: en Android no sabe.
        }
    }
}
