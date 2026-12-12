//! JNI surface consumed by the Kotlin `ExwaCore` object.
//!
//! Methods (Kotlin object instance methods):
//!   nativeStart(configJson: String): Int
//!   nativeRequest(json: String): String
//!   nativeStop()
//!   nativeVersion(): String

use jni::objects::{JClass, JString};
use jni::JNIEnv;
use log::info;

const JNI_VERSION: jni::sys::jint = jni::sys::JNI_VERSION_1_6;

#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: jni::JavaVM, _reserved: *mut std::ffi::c_void) -> jni::sys::jint {
    #[cfg(target_os = "android")]
    {
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("exwa-core"),
        );
    }
    let _ = vm;
    JNI_VERSION
}

fn to_rust_string(env: &mut JNIEnv, s: &JString) -> String {
    match env.get_string(s) {
        Ok(v) => v.to_string_lossy().into_owned(),
        Err(_) => String::new(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_orubus_exwa_data_ExwaCore_nativeStart<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    config: JString<'local>,
) -> jni::sys::jint {
    let cfg = to_rust_string(&mut env, &config);
    let config = crate::EngineConfig::from_json(&cfg);
    info!("exwa core starting (db={})", config.db_path);
    let port = crate::start(config);
    port
}

#[no_mangle]
pub extern "system" fn Java_app_orubus_exwa_data_ExwaCore_nativeRequest<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    json: JString<'local>,
) -> JString<'local> {
    let input = to_rust_string(&mut env, &json);
    let response = crate::request(&input);
    match env.new_string(response) {
        Ok(s) => s,
        Err(_) => env
            .new_string("{\"ok\":false,\"error\":\"jni string alloc failed\"}")
            .expect("fallback string"),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_orubus_exwa_data_ExwaCore_nativeStop(_env: JNIEnv, _class: JClass) {
    crate::stop();
}

#[no_mangle]
pub extern "system" fn Java_app_orubus_exwa_data_ExwaCore_nativeVersion<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    env.new_string(crate::version())
        .unwrap_or_else(|_| env.new_string("unknown").expect("version fallback"))
}
