#include <jni.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include "python-runtime.h"
#include "sandbox-frame-jni.h"
JNIEXPORT jstring JNICALL Java_nodellm_android_SandboxPythonNative_run(JNIEnv *env,jobject instance,jbyteArray bytes,jbyteArray frameBytes) {
    (void)instance;const jsize size=(*env)->GetArrayLength(env,bytes);
    if (size<1 || size>32768) return (*env)->NewStringUTF(env,"ERROR\nCodice Python oltre 32 KiB o vuoto");
    char *source=malloc(size);if(!source)return (*env)->NewStringUTF(env,"ERROR\nMemoria sandbox non disponibile");
    (*env)->GetByteArrayRegion(env,bytes,0,size,(jbyte *)source);
    if ((*env)->ExceptionCheck(env)) { free(source);return NULL; }
    char output[16384];size_t written=0;
    char *frame=NULL;size_t frameLength=0;NodeModules modules;
    const char *frameMessage=nodellm_sandbox_read_frame(env,frameBytes,&frame,&frameLength,&modules);
    if(frameMessage){char reply[160];free(source);free(frame);snprintf(reply,sizeof reply,"ERROR\n%s",frameMessage);return (*env)->NewStringUTF(env,reply);}
    int status=nodellm_python_run(source,size,frame,frameLength,output,sizeof(output),&written);free(source);free(frame);
    if(status<0)return (*env)->NewStringUTF(env,"ERROR\nSorgente Python non valido o memoria runtime non disponibile");
    const char *prefix=status==0 ? "OK\n" : "ERROR\n";size_t header=strlen(prefix);
    jbyteArray data=(*env)->NewByteArray(env,header+written);if(!data)return NULL;
    (*env)->SetByteArrayRegion(env,data,0,header,(const jbyte *)prefix);
    (*env)->SetByteArrayRegion(env,data,header,written,(const jbyte *)output);
    jclass strings=(*env)->FindClass(env,"java/lang/String");
    jmethodID constructor=(*env)->GetMethodID(env,strings,"<init>","([BLjava/lang/String;)V");
    return (*env)->NewObject(env,strings,constructor,data,(*env)->NewStringUTF(env,"UTF-8"));
}
