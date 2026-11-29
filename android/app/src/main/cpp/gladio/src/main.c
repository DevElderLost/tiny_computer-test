#include "gl_context.h"

JNIEXPORT jlong JNICALL
Java_com_example_tiny_1computer_gladio_GladioRenderer_createGLContext(JNIEnv *env, jobject obj,
                                                                  jint clientFd) {
    GLContext* context = createGLContext(env, obj, clientFd);
    return (jlong)context;
}

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_gladio_GladioRenderer_destroyGLContext(JNIEnv *env, jobject obj,
                                                                   jlong contextPtr) {
    destroyGLContext(env, (GLContext*)contextPtr);
}

JNIEXPORT jlong JNICALL
Java_com_example_tiny_1computer_gladio_GladioRenderer_createGLXContext(JNIEnv *env, jobject obj,
                                                                   jint contextId, jlong sharedContextPtr) {
    GLXContext* context = createGLXContext(contextId, (GLXContext*)sharedContextPtr);
    return (jlong)context;
}

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_gladio_GladioRenderer_destroyGLXContext(JNIEnv *env, jobject obj,
                                                                    jlong contextPtr) {
    destroyGLXContext((GLXContext*)contextPtr);
}