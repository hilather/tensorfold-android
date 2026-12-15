#include <jni.h>
#include <stdlib.h>
#include <stdint.h>
#include <stddef.h>

typedef struct {
    uint32_t generated;
    uint32_t decode_ms;
    uint32_t prefill_tokens;
    uint32_t prefill_ms;
    uint32_t mtp_accepted;
    uint32_t mtp_drafted;
    uint64_t cache_hits;
    uint64_t cache_misses;
    float first256_tps;
    float last256_tps;
    float pace_tps;
    uint32_t pinned_slots;
    uint32_t cache_slots;
} TfStats;

extern int tf_vk_chat_generate_messages(const char*,const uint8_t*,size_t,void(*)(void*,const uint8_t*,size_t),void*);
extern void tf_vk_chat_stop(void);
extern void tf_vk_chat_set_pace(float tps);
extern void tf_vk_chat_stats(TfStats *out);
extern int tf_chat_generate_messages(const char*,const uint8_t*,size_t,void(*)(void*,const uint8_t*,size_t),void*);
extern void tf_chat_stop(void);

typedef struct {JNIEnv *env; jobject stream; jmethodID method;} Callback;
static void output(void *opaque,const uint8_t *bytes,size_t n){Callback*c=opaque;JNIEnv*e=c->env;if((*e)->ExceptionCheck(e))return;jbyteArray a=(*e)->NewByteArray(e,(jsize)n);if(!a)return;(*e)->SetByteArrayRegion(e,a,0,(jsize)n,(const jbyte*)bytes);(*e)->CallVoidMethod(e,c->stream,c->method,a);(*e)->DeleteLocalRef(e,a);}

JNIEXPORT void JNICALL Java_com_thinkoff_tensorfold_EngineBridge_generateNative(JNIEnv*e,jclass cls,jstring model,jbyteArray prompt,jobject stream){(void)cls;const char*m=(*e)->GetStringUTFChars(e,model,0);if(!m)return;jbyte*p=(*e)->GetByteArrayElements(e,prompt,0);if(!p){(*e)->ReleaseStringUTFChars(e,model,m);return;}jclass sc=(*e)->GetObjectClass(e,stream);jmethodID method=(*e)->GetMethodID(e,sc,"token","([B)V");if(!method)goto done;Callback c={e,stream,method};size_t plen=(size_t)(*e)->GetArrayLength(e,prompt);int code=-2;const char*dis=getenv("TF_DISABLE_VULKAN");if(!dis||dis[0]!='1'){code=tf_vk_chat_generate_messages(m,(const uint8_t*)p,plen,output,&c);}if(code==-2){setenv("TF_CPU_EXPERT_POOL_BYTES","67108864",1);setenv("TF_QWEN4_RESIDENT_Q8","1",1);setenv("TF_CPU_THREADS","6",1);code=tf_chat_generate_messages(m,(const uint8_t*)p,plen,output,&c);}if(code&&!(*e)->ExceptionCheck(e)){jclass err=(*e)->FindClass(e,"java/lang/IllegalStateException");(*e)->ThrowNew(e,err,"TensorFold generation failed; check model files and memory");}done:(*e)->DeleteLocalRef(e,sc);(*e)->ReleaseByteArrayElements(e,prompt,p,JNI_ABORT);(*e)->ReleaseStringUTFChars(e,model,m);}

JNIEXPORT void JNICALL Java_com_thinkoff_tensorfold_EngineBridge_stopNative(JNIEnv*e,jclass c){(void)e;(void)c;tf_vk_chat_stop();tf_chat_stop();}

JNIEXPORT void JNICALL Java_com_thinkoff_tensorfold_EngineBridge_resetNative(JNIEnv*e,jclass c){(void)e;(void)c;}

JNIEXPORT void JNICALL Java_com_thinkoff_tensorfold_EngineBridge_setPaceNative(JNIEnv*e,jclass c,jfloat tps){(void)e;(void)c;tf_vk_chat_set_pace((float)tps);}

JNIEXPORT jlongArray JNICALL Java_com_thinkoff_tensorfold_EngineBridge_statsNative(JNIEnv*e,jclass c){
    (void)c;
    TfStats s = {0};
    tf_vk_chat_stats(&s);
    jlongArray out = (*e)->NewLongArray(e, 13);
    if (!out) return NULL;
    jlong vals[13];
    vals[0] = (jlong)s.generated;
    vals[1] = (jlong)s.decode_ms;
    vals[2] = (jlong)s.prefill_tokens;
    vals[3] = (jlong)s.prefill_ms;
    vals[4] = (jlong)s.mtp_accepted;
    vals[5] = (jlong)s.mtp_drafted;
    vals[6] = (jlong)s.cache_hits;
    vals[7] = (jlong)s.cache_misses;
    vals[8] = (jlong)(s.first256_tps * 1000.0f);
    vals[9] = (jlong)(s.last256_tps * 1000.0f);
    vals[10] = (jlong)(s.pace_tps * 1000.0f);
    vals[11] = (jlong)s.pinned_slots;
    vals[12] = (jlong)s.cache_slots;
    (*e)->SetLongArrayRegion(e, out, 0, 13, vals);
    return out;
}
