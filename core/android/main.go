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
*/
import "C"

import (
	"context"
	"encoding/json"
	"os"
	"runtime"
	"sync"
	"time"
	"unsafe"

	"github.com/only-ports/placebo-app/core"
	_ "golang.org/x/crypto/x509roots/fallback" // used when the certificates of the system can not be read
)

func main() {}

// Two threads are enough for hundreds of megabits. With one for every core most of the work on an ordinary line is waking
// them up, and that is battery.
func init() { runtime.GOMAXPROCS(2) }

var (
	engine = core.NewEngine(changed)

	mu      sync.Mutex
	version int
	news    = make(chan struct{})
	stop    context.CancelFunc
	stopped chan struct{}
)

func changed() {
	mu.Lock()
	defer mu.Unlock()
	version++
	close(news)
	news = make(chan struct{})
}

func text(env *C.JNIEnv, s C.jstring) string {
	c := C.get_utf(env, s)
	defer C.free_utf(env, s, c)
	return C.GoString(c)
}

// answer is JSON in UTF-8. As a string of Java it would need another encoding, and titles of links may have emoji.
func answer(env *C.JNIEnv, v any, err error) C.jbyteArray {
	if err != nil {
		v = map[string]any{"problem": core.AsProblem(err)}
	}
	data, _ := json.Marshal(v)
	return C.new_bytes(env, unsafe.Pointer(&data[0]), C.int(len(data)))
}

//export Java_io_github_onlyports_placebo_Core_read
func Java_io_github_onlyports_placebo_Core_read(env *C.JNIEnv, _ C.jobject, s C.jstring) C.jbyteArray {
	found, err := core.Read(text(env, s))
	return answer(env, map[string]any{"servers": found}, err)
}

//export Java_io_github_onlyports_placebo_Core_cleanSite
func Java_io_github_onlyports_placebo_Core_cleanSite(env *C.JNIEnv, _ C.jobject, s C.jstring) C.jbyteArray {
	site, err := core.CleanSite(text(env, s))
	return answer(env, map[string]any{"site": site}, err)
}

//export Java_io_github_onlyports_placebo_Core_check
func Java_io_github_onlyports_placebo_Core_check(env *C.JNIEnv, _ C.jobject, s C.jstring) C.jbyteArray {
	took, err := core.Check(context.Background(), text(env, s))
	return answer(env, map[string]any{"took": took.Milliseconds()}, err)
}

//export Java_io_github_onlyports_placebo_Core_list
func Java_io_github_onlyports_placebo_Core_list(env *C.JNIEnv, _ C.jobject, id, s C.jstring, phone C.jint) C.jbyteArray {
	list, err := engine.List(context.Background(), core.Server{ID: text(env, id), Text: text(env, s)}, int(phone))
	return answer(env, map[string]any{"list": list}, err)
}

//export Java_io_github_onlyports_placebo_Core_set
func Java_io_github_onlyports_placebo_Core_set(env *C.JNIEnv, _ C.jobject, s C.jstring) C.jbyteArray {
	var settings core.Settings
	err := json.Unmarshal([]byte(text(env, s)), &settings)
	if err == nil {
		err = engine.Set(settings)
	}
	return answer(env, struct{}{}, err)
}

//export Java_io_github_onlyports_placebo_Core_network
func Java_io_github_onlyports_placebo_Core_network(env *C.JNIEnv, _ C.jobject) C.jbyteArray {
	return answer(env, core.Interface(), nil)
}

// start takes the descriptor of the tunnel for itself.
//
//export Java_io_github_onlyports_placebo_Core_start
func Java_io_github_onlyports_placebo_Core_start(_ *C.JNIEnv, object C.jobject, fd C.jint) {
	end()
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	mu.Lock()
	stop, stopped = cancel, done
	mu.Unlock()
	go func() {
		defer close(done)
		_ = engine.Serve(ctx, os.NewFile(uintptr(fd), "tunnel"))
	}()
}

func end() {
	mu.Lock()
	cancel, done := stop, stopped
	stop = nil
	mu.Unlock()
	if cancel != nil {
		cancel()
		<-done
	}
}

//export Java_io_github_onlyports_placebo_Core_stop
func Java_io_github_onlyports_placebo_Core_stop(*C.JNIEnv, C.jobject) { end() }

//export Java_io_github_onlyports_placebo_Core_moved
func Java_io_github_onlyports_placebo_Core_moved(_ *C.JNIEnv, object C.jobject, isOnline C.jboolean) {
	engine.Network(isOnline != 0)
}

// status waits until something has changed since the given version, but not longer than the given milliseconds.
//
//export Java_io_github_onlyports_placebo_Core_status
func Java_io_github_onlyports_placebo_Core_status(env *C.JNIEnv, _ C.jobject, seen, wait C.jint) C.jbyteArray {
	mu.Lock()
	now, change := version, news
	mu.Unlock()
	if now == int(seen) {
		select {
		case <-change:
		case <-time.After(time.Duration(wait) * time.Millisecond):
		}
	}
	mu.Lock()
	now = version
	mu.Unlock()
	return answer(env, struct {
		Version int `json:"version"`
		core.Status
	}{now, engine.Status()}, nil)
}

//export Java_io_github_onlyports_placebo_Core_journal
func Java_io_github_onlyports_placebo_Core_journal(env *C.JNIEnv, _ C.jobject) C.jbyteArray {
	return answer(env, engine.Journal(), nil)
}
