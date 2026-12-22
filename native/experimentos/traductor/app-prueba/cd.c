#include <jni.h>
#include <unistd.h>
JNIEXPORT jint JNICALL Java_dev_prueba_traductor_Servidor_chdir(JNIEnv *e, jclass c, jstring s) { const char *p = (*e)->GetStringUTFChars(e, s, 0); int r = chdir(p); (*e)->ReleaseStringUTFChars(e, s, p); return r; }
