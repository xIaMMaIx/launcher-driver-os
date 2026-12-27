//! Minimal zero-dependency JNI and Android libjnigraphics FFI bindings.
//! Compatible with Android API 25 (Android 7.1) through Android 16 (API 36),
//! across armeabi-v7a, arm64-v8a, x86, and x86_64.

#![allow(non_camel_case_types, non_snake_case, dead_code)]

use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int, c_void};

pub type jboolean = u8;
pub type jint = i32;
pub type jlong = i64;
pub type jfloat = f32;
pub type jsize = jint;

pub type jobject = *mut c_void;
pub type jclass = jobject;
pub type jstring = jobject;
pub type jarray = jobject;
pub type jintArray = jarray;
pub type jfloatArray = jarray;

pub const JNI_TRUE: jboolean = 1;
pub const JNI_FALSE: jboolean = 0;

/// Partial JNIEnv function pointer table containing the exact offsets defined
/// by the JNI specification (stable since Java 1.1 / Android 1.0).
#[repr(C)]
pub struct JNINativeInterface {
    pub reserved0: *mut c_void,
    pub reserved1: *mut c_void,
    pub reserved2: *mut c_void,
    pub reserved3: *mut c_void,
    pub GetVersion: *const c_void,
    pub DefineClass: *const c_void,
    pub FindClass: *const c_void,
    pub FromReflectedMethod: *const c_void,
    pub FromReflectedField: *const c_void,
    pub ToReflectedMethod: *const c_void,
    pub GetSuperclass: *const c_void,
    pub IsAssignableFrom: *const c_void,
    pub ToReflectedField: *const c_void,
    pub Throw: *const c_void,
    pub ThrowNew: *const c_void,
    pub ExceptionOccurred: *const c_void,
    pub ExceptionDescribe: *const c_void,
    pub ExceptionClear: *const c_void,
    pub FatalError: *const c_void,
    pub PushLocalFrame: *const c_void,
    pub PopLocalFrame: *const c_void,
    pub NewGlobalRef: *const c_void,
    pub DeleteGlobalRef: *const c_void,
    pub DeleteLocalRef: *const c_void,
    pub IsSameObject: *const c_void,
    pub NewLocalRef: *const c_void,
    pub EnsureLocalCapacity: *const c_void,
    pub AllocObject: *const c_void,
    pub NewObject: *const c_void,
    pub NewObjectV: *const c_void,
    pub NewObjectA: *const c_void,
    pub GetObjectClass: *const c_void,
    pub IsInstanceOf: *const c_void,
    pub GetMethodID: *const c_void,
    pub CallObjectMethod: *const c_void,
    pub CallObjectMethodV: *const c_void,
    pub CallObjectMethodA: *const c_void,
    pub CallBooleanMethod: *const c_void,
    pub CallBooleanMethodV: *const c_void,
    pub CallBooleanMethodA: *const c_void,
    pub CallByteMethod: *const c_void,
    pub CallByteMethodV: *const c_void,
    pub CallByteMethodA: *const c_void,
    pub CallCharMethod: *const c_void,
    pub CallCharMethodV: *const c_void,
    pub CallCharMethodA: *const c_void,
    pub CallShortMethod: *const c_void,
    pub CallShortMethodV: *const c_void,
    pub CallShortMethodA: *const c_void,
    pub CallIntMethod: *const c_void,
    pub CallIntMethodV: *const c_void,
    pub CallIntMethodA: *const c_void,
    pub CallLongMethod: *const c_void,
    pub CallLongMethodV: *const c_void,
    pub CallLongMethodA: *const c_void,
    pub CallFloatMethod: *const c_void,
    pub CallFloatMethodV: *const c_void,
    pub CallFloatMethodA: *const c_void,
    pub CallDoubleMethod: *const c_void,
    pub CallDoubleMethodV: *const c_void,
    pub CallDoubleMethodA: *const c_void,
    pub CallVoidMethod: *const c_void,
    pub CallVoidMethodV: *const c_void,
    pub CallVoidMethodA: *const c_void,
    pub CallNonvirtualObjectMethod: *const c_void,
    pub CallNonvirtualObjectMethodV: *const c_void,
    pub CallNonvirtualObjectMethodA: *const c_void,
    pub CallNonvirtualBooleanMethod: *const c_void,
    pub CallNonvirtualBooleanMethodV: *const c_void,
    pub CallNonvirtualBooleanMethodA: *const c_void,
    pub CallNonvirtualByteMethod: *const c_void,
    pub CallNonvirtualByteMethodV: *const c_void,
    pub CallNonvirtualByteMethodA: *const c_void,
    pub CallNonvirtualCharMethod: *const c_void,
    pub CallNonvirtualCharMethodV: *const c_void,
    pub CallNonvirtualCharMethodA: *const c_void,
    pub CallNonvirtualShortMethod: *const c_void,
    pub CallNonvirtualShortMethodV: *const c_void,
    pub CallNonvirtualShortMethodA: *const c_void,
    pub CallNonvirtualIntMethod: *const c_void,
    pub CallNonvirtualIntMethodV: *const c_void,
    pub CallNonvirtualIntMethodA: *const c_void,
    pub CallNonvirtualLongMethod: *const c_void,
    pub CallNonvirtualLongMethodV: *const c_void,
    pub CallNonvirtualLongMethodA: *const c_void,
    pub CallNonvirtualFloatMethod: *const c_void,
    pub CallNonvirtualFloatMethodV: *const c_void,
    pub CallNonvirtualFloatMethodA: *const c_void,
    pub CallNonvirtualDoubleMethod: *const c_void,
    pub CallNonvirtualDoubleMethodV: *const c_void,
    pub CallNonvirtualDoubleMethodA: *const c_void,
    pub CallNonvirtualVoidMethod: *const c_void,
    pub CallNonvirtualVoidMethodV: *const c_void,
    pub CallNonvirtualVoidMethodA: *const c_void,
    pub GetFieldID: *const c_void,
    pub GetObjectField: *const c_void,
    pub GetBooleanField: *const c_void,
    pub GetByteField: *const c_void,
    pub GetCharField: *const c_void,
    pub GetShortField: *const c_void,
    pub GetIntField: *const c_void,
    pub GetLongField: *const c_void,
    pub GetFloatField: *const c_void,
    pub GetDoubleField: *const c_void,
    pub SetObjectField: *const c_void,
    pub SetBooleanField: *const c_void,
    pub SetByteField: *const c_void,
    pub SetCharField: *const c_void,
    pub SetShortField: *const c_void,
    pub SetIntField: *const c_void,
    pub SetLongField: *const c_void,
    pub SetFloatField: *const c_void,
    pub SetDoubleField: *const c_void,
    pub GetStaticMethodID: *const c_void,
    pub CallStaticObjectMethod: *const c_void,
    pub CallStaticObjectMethodV: *const c_void,
    pub CallStaticObjectMethodA: *const c_void,
    pub CallStaticBooleanMethod: *const c_void,
    pub CallStaticBooleanMethodV: *const c_void,
    pub CallStaticBooleanMethodA: *const c_void,
    pub CallStaticByteMethod: *const c_void,
    pub CallStaticByteMethodV: *const c_void,
    pub CallStaticByteMethodA: *const c_void,
    pub CallStaticCharMethod: *const c_void,
    pub CallStaticCharMethodV: *const c_void,
    pub CallStaticCharMethodA: *const c_void,
    pub CallStaticShortMethod: *const c_void,
    pub CallStaticShortMethodV: *const c_void,
    pub CallStaticShortMethodA: *const c_void,
    pub CallStaticIntMethod: *const c_void,
    pub CallStaticIntMethodV: *const c_void,
    pub CallStaticIntMethodA: *const c_void,
    pub CallStaticLongMethod: *const c_void,
    pub CallStaticLongMethodV: *const c_void,
    pub CallStaticLongMethodA: *const c_void,
    pub CallStaticFloatMethod: *const c_void,
    pub CallStaticFloatMethodV: *const c_void,
    pub CallStaticFloatMethodA: *const c_void,
    pub CallStaticDoubleMethod: *const c_void,
    pub CallStaticDoubleMethodV: *const c_void,
    pub CallStaticDoubleMethodA: *const c_void,
    pub CallStaticVoidMethod: *const c_void,
    pub CallStaticVoidMethodV: *const c_void,
    pub CallStaticVoidMethodA: *const c_void,
    pub GetStaticFieldID: *const c_void,
    pub GetStaticObjectField: *const c_void,
    pub GetStaticBooleanField: *const c_void,
    pub GetStaticByteField: *const c_void,
    pub GetStaticCharField: *const c_void,
    pub GetStaticShortField: *const c_void,
    pub GetStaticIntField: *const c_void,
    pub GetStaticLongField: *const c_void,
    pub GetStaticFloatField: *const c_void,
    pub GetStaticDoubleField: *const c_void,
    pub SetStaticObjectField: *const c_void,
    pub SetStaticBooleanField: *const c_void,
    pub SetStaticByteField: *const c_void,
    pub SetStaticCharField: *const c_void,
    pub SetStaticShortField: *const c_void,
    pub SetStaticIntField: *const c_void,
    pub SetStaticLongField: *const c_void,
    pub SetStaticFloatField: *const c_void,
    pub SetStaticDoubleField: *const c_void,
    pub NewString: *const c_void,
    pub GetStringLength: *const c_void,
    pub GetStringChars: *const c_void,
    pub ReleaseStringChars: *const c_void,
    pub NewStringUTF: unsafe extern "C" fn(*mut JNIEnv, *const c_char) -> jstring,
    pub GetStringUTFLength: *const c_void,
    pub GetStringUTFChars: unsafe extern "C" fn(*mut JNIEnv, jstring, *mut jboolean) -> *const c_char,
    pub ReleaseStringUTFChars: unsafe extern "C" fn(*mut JNIEnv, jstring, *const c_char),
    pub GetArrayLength: unsafe extern "C" fn(*mut JNIEnv, jarray) -> jsize,
    pub NewObjectArray: *const c_void,
    pub GetObjectArrayElement: *const c_void,
    pub SetObjectArrayElement: *const c_void,
    pub NewBooleanArray: *const c_void,
    pub NewByteArray: *const c_void,
    pub NewCharArray: *const c_void,
    pub NewShortArray: *const c_void,
    pub NewIntArray: unsafe extern "C" fn(*mut JNIEnv, jsize) -> jintArray,
    pub NewLongArray: *const c_void,
    pub NewFloatArray: unsafe extern "C" fn(*mut JNIEnv, jsize) -> jfloatArray,
    pub NewDoubleArray: *const c_void,
    pub GetBooleanArrayElements: *const c_void,
    pub GetByteArrayElements: *const c_void,
    pub GetCharArrayElements: *const c_void,
    pub GetShortArrayElements: *const c_void,
    pub GetIntArrayElements: *const c_void,
    pub GetLongArrayElements: *const c_void,
    pub GetFloatArrayElements: *const c_void,
    pub GetDoubleArrayElements: *const c_void,
    pub ReleaseBooleanArrayElements: *const c_void,
    pub ReleaseByteArrayElements: *const c_void,
    pub ReleaseCharArrayElements: *const c_void,
    pub ReleaseShortArrayElements: *const c_void,
    pub ReleaseIntArrayElements: *const c_void,
    pub ReleaseLongArrayElements: *const c_void,
    pub ReleaseFloatArrayElements: *const c_void,
    pub ReleaseDoubleArrayElements: *const c_void,
    pub GetBooleanArrayRegion: *const c_void,
    pub GetByteArrayRegion: *const c_void,
    pub GetCharArrayRegion: *const c_void,
    pub GetShortArrayRegion: *const c_void,
    pub GetIntArrayRegion: unsafe extern "C" fn(*mut JNIEnv, jintArray, jsize, jsize, *mut jint),
    pub GetLongArrayRegion: *const c_void,
    pub GetFloatArrayRegion: unsafe extern "C" fn(*mut JNIEnv, jfloatArray, jsize, jsize, *mut jfloat),
    pub GetDoubleArrayRegion: *const c_void,
    pub SetBooleanArrayRegion: *const c_void,
    pub SetByteArrayRegion: *const c_void,
    pub SetCharArrayRegion: *const c_void,
    pub SetShortArrayRegion: *const c_void,
    pub SetIntArrayRegion: unsafe extern "C" fn(*mut JNIEnv, jintArray, jsize, jsize, *const jint),
    pub SetLongArrayRegion: *const c_void,
    pub SetFloatArrayRegion: unsafe extern "C" fn(*mut JNIEnv, jfloatArray, jsize, jsize, *const jfloat),
    pub SetDoubleArrayRegion: *const c_void,
}

pub type JNIEnv = *const JNINativeInterface;

/// Safely read a Java jstring into a Rust String.
/// Handles standard UTF-8 (and Android modified UTF-8 gracefully).
pub unsafe fn jstring_to_string(env: *mut JNIEnv, s: jstring) -> String {
    if env.is_null() || s.is_null() {
        return String::new();
    }
    let funcs = *env;
    let ptr = ((*funcs).GetStringUTFChars)(env, s, std::ptr::null_mut());
    if ptr.is_null() {
        return String::new();
    }
    let out = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    ((*funcs).ReleaseStringUTFChars)(env, s, ptr);
    out
}

/// Safely create a Java jstring from a Rust &str.
pub unsafe fn string_to_jstring(env: *mut JNIEnv, s: &str) -> jstring {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let funcs = *env;
    // Strip interior NUL bytes just in case
    let cstr = match CString::new(s) {
        Ok(c) => c,
        Err(_) => CString::new(s.replace('\0', "")).unwrap_or_default(),
    };
    ((*funcs).NewStringUTF)(env, cstr.as_ptr())
}

/// Write a slice of f32 into an existing Java float[] buffer (zero allocation!).
pub unsafe fn write_float_array(env: *mut JNIEnv, arr: jfloatArray, data: &[f32]) -> jint {
    if env.is_null() || arr.is_null() || data.is_empty() {
        return 0;
    }
    let funcs = *env;
    let cap = ((*funcs).GetArrayLength)(env, arr) as usize;
    let len = cap.min(data.len());
    if len > 0 {
        ((*funcs).SetFloatArrayRegion)(env, arr, 0, len as jsize, data.as_ptr());
    }
    len as jint
}

/// Write a slice of i32 into an existing Java int[] buffer (zero allocation!).
pub unsafe fn write_int_array(env: *mut JNIEnv, arr: jintArray, data: &[i32]) -> jint {
    if env.is_null() || arr.is_null() || data.is_empty() {
        return 0;
    }
    let funcs = *env;
    let cap = ((*funcs).GetArrayLength)(env, arr) as usize;
    let len = cap.min(data.len());
    if len > 0 {
        ((*funcs).SetIntArrayRegion)(env, arr, 0, len as jsize, data.as_ptr());
    }
    len as jint
}

// ---------------------------------------------------------------------------
// Android libjnigraphics.so bindings (available on Android API 8+ / 7.1+)
// Allows Rust to write pixels directly into Android Bitmap memory with 0 GC!
// ---------------------------------------------------------------------------
#[repr(C)]
#[derive(Default, Debug, Clone, Copy)]
pub struct AndroidBitmapInfo {
    pub width: u32,
    pub height: u32,
    pub stride: u32,
    pub format: i32,
    pub flags: u32,
}

pub const ANDROID_BITMAP_RESULT_SUCCESS: c_int = 0;
pub const ANDROID_BITMAP_FORMAT_RGB_565: i32 = 4;

#[cfg(target_os = "android")]
#[link(name = "jnigraphics")]
extern "C" {
    pub fn AndroidBitmap_getInfo(
        env: *mut JNIEnv,
        jbitmap: jobject,
        info: *mut AndroidBitmapInfo,
    ) -> c_int;

    pub fn AndroidBitmap_lockPixels(
        env: *mut JNIEnv,
        jbitmap: jobject,
        addr_ptr: *mut *mut c_void,
    ) -> c_int;

    pub fn AndroidBitmap_unlockPixels(env: *mut JNIEnv, jbitmap: jobject) -> c_int;
}
