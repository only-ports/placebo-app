//go:build android

// The bridge between the app for Android and the core, see Core.kt. Everything goes as JSON, so there are few functions.
package main

/*
#include <jni.h>
#include <stdlib.h>

static inline const char *get_utf(JNIEnv *env, jstring s) { return (*env)->GetStringUTFChars(env, s, NULL); }
static inline void free_utf(JNIEnv *env, jstring s, const char *c) { (*env)->ReleaseStringUTFChars(env, s, c); }
static inline jbyteArray new_bytes(JNIEnv *env, const void *data, int size) {
	jbyteArray a = (*env)->NewByteArray(env, size);
	if (a != NULL) (*env)->SetByteArrayRegion(env, a, 0, size, data);
	return a;
}
static inline jsize size_of(JNIEnv *env, jbyteArray a) { return (*env)->GetArrayLength(env, a); }
static inline void get_bytes(JNIEnv *env, jbyteArray a, jsize size, void *to) { (*env)->GetByteArrayRegion(env, a, 0, size, to); }

static JavaVM *vm;
static jobject owner;
static jmethodID may_enter;

static inline void remember(JNIEnv *env, jobject object) {
	if (owner != NULL) return;
	(*env)->GetJavaVM(env, &vm);
	may_enter = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, object), "mayEnter", "(I[BI[BI)Z");
	owner = (*env)->NewGlobalRef(env, object);
}

// The thread belongs to Go, so Java gets to know it only for the time of the question.
static inline int ask_may_enter(int protocol, const void *from, int from_size, int from_port, const void *to, int to_size, int to_port) {
	JNIEnv *env;
	int is_known = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK;
	if (!is_known && (*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return 0;
	(*env)->PushLocalFrame(env, 4);
	jboolean may = (*env)->CallBooleanMethod(env, owner, may_enter, protocol, new_bytes(env, from, from_size), from_port, new_bytes(env, to, to_size), to_port);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionClear(env);
		may = JNI_FALSE;
	}
	(*env)->PopLocalFrame(env, NULL);
	if (!is_known) (*vm)->DetachCurrentThread(vm);
	return may;
}
*/
import "C"

import (
	"os"
	"runtime"
	"unsafe"

	"github.com/only-ports/placebo-app/core"
	_ "golang.org/x/crypto/x509roots/fallback" // used when the certificates of the system can not be read
)

func main() {}

// Two threads are enough for hundreds of megabits. With one for every core most of the work on an ordinary line is waking
// them up, and that is battery.
func init() { runtime.GOMAXPROCS(2) }

var remote = core.NewRemote()

func text(env *C.JNIEnv, s C.jstring) string {
	c := C.get_utf(env, s)
	defer C.free_utf(env, s, c)
	return C.GoString(c)
}

// answer is called with a question and its arguments, which are JSON in UTF-8 too.
//
//export Java_io_github_onlyports_placebo_Core_answer
func Java_io_github_onlyports_placebo_Core_answer(env *C.JNIEnv, _ C.jobject, method C.jstring, args C.jbyteArray) C.jbyteArray {
	data := make([]byte, C.size_of(env, args))
	if len(data) > 0 {
		C.get_bytes(env, args, C.jsize(len(data)), unsafe.Pointer(&data[0]))
	}
	out := remote.Ask(text(env, method), data)
	return C.new_bytes(env, unsafe.Pointer(&out[0]), C.int(len(out)))
}

// guard tells whether the system has to be asked about every connection, which costs a little.
//
//export Java_io_github_onlyports_placebo_Core_guard
func Java_io_github_onlyports_placebo_Core_guard(env *C.JNIEnv, object C.jobject, isOn C.jboolean) {
	if isOn == 0 {
		remote.SetGuard(nil)
		return
	}
	C.remember(env, object)
	remote.SetGuard(func(c core.Conversation) bool {
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()
		from, to := c.From.Addr().AsSlice(), c.To.Addr().AsSlice()
		return C.ask_may_enter(C.int(c.Protocol), unsafe.Pointer(&from[0]), C.int(len(from)), C.int(c.From.Port()),
			unsafe.Pointer(&to[0]), C.int(len(to)), C.int(c.To.Port())) != 0
	})
}

// start takes the descriptor of the tunnel for itself.
//
//export Java_io_github_onlyports_placebo_Core_start
func Java_io_github_onlyports_placebo_Core_start(_ *C.JNIEnv, object C.jobject, fd C.jint) {
	remote.Start(os.NewFile(uintptr(fd), "tunnel"))
}

//export Java_io_github_onlyports_placebo_Core_stop
func Java_io_github_onlyports_placebo_Core_stop(*C.JNIEnv, C.jobject) { remote.Stop() }

//export Java_io_github_onlyports_placebo_Core_moved
func Java_io_github_onlyports_placebo_Core_moved(_ *C.JNIEnv, object C.jobject, isOnline C.jboolean) {
	remote.Network(isOnline != 0)
}
