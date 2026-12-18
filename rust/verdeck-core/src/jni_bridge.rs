use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring, JNI_TRUE};
use jni::JNIEnv;
use serde::Serialize;

use crate::model::{AppUpsertRequest, InstalledAppSnapshot, JniEnvelope, SortMode, TrackedApp};
use crate::query::build_shelf_items;
use crate::store::{
    export_backup_json, import_backup_json, load_all, move_app, remove_app, restore_app,
    toggle_pin, upsert_app,
};
use crate::updater::check_updates_and_build_shelf;
use crate::url_source::detect_update_source;

fn read_jstring(env: &mut JNIEnv<'_>, input: &JString<'_>) -> Result<String, String> {
    if input.is_null() {
        return Err("JNI 字符串参数为 null".to_string());
    }
    let java_str = env
        .get_string(input)
        .map_err(|e| format!("读取 JNI 字符串失败：{e}"))?;
    Ok(java_str.into())
}

fn read_optional_jstring(env: &mut JNIEnv<'_>, input: &JString<'_>) -> Result<Option<String>, String> {
    if input.is_null() {
        return Ok(None);
    }
    read_jstring(env, input).map(Some)
}

fn to_jstring<T: Serialize>(env: &mut JNIEnv<'_>, result: Result<T, String>) -> jstring {
    let payload = match result {
        Ok(data) => JniEnvelope::ok(data),
        Err(msg) => JniEnvelope::<T>::err(msg),
    };
    let json = serde_json::to_string(&payload).unwrap_or_else(|e| {
        format!(r#"{{"ok":false,"error":"JSON 序列化失败：{}"}}"#, e)
    });
    match env.new_string(json) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn run_guarded<T, F>(env: &mut JNIEnv<'_>, f: F) -> jstring
where
    T: Serialize,
    F: FnOnce(&mut JNIEnv<'_>) -> Result<T, String>,
{
    let outcome = catch_unwind(AssertUnwindSafe(|| f(env)));
    let result = match outcome {
        Ok(res) => res,
        Err(_) => Err("Rust 核心引擎发生未预期异常".to_string()),
    };
    to_jstring(env, result)
}

fn parse_sort_mode(raw: &str) -> SortMode {
    match raw.trim() {
        "updatesFirst" => SortMode::UpdatesFirst,
        "nameAsc" => SortMode::NameAsc,
        _ => SortMode::Manual,
    }
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeListShelf<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    installed_json: JString<'local>,
    search_query: JString<'local>,
    sort_mode: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let inst_raw = read_jstring(env, &installed_json)?;
        let query = read_optional_jstring(env, &search_query)?.unwrap_or_default();
        let mode_raw = read_optional_jstring(env, &sort_mode)?.unwrap_or_default();

        let installed: Vec<InstalledAppSnapshot> = serde_json::from_str(&inst_raw)
            .map_err(|e| format!("已装应用数据格式错误：{e}"))?;
        let tracked = load_all(&dir).map_err(|e| e.to_string())?;
        Ok(build_shelf_items(&tracked, &installed, &query, parse_sort_mode(&mode_raw)))
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeTrackedPackages<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let tracked = load_all(&dir).map_err(|e| e.to_string())?;
        let packages: Vec<String> = tracked.into_iter().map(|t| t.package_name).collect();
        Ok(packages)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeUpsertApp<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    request_json: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let req_raw = read_jstring(env, &request_json)?;
        let req: AppUpsertRequest =
            serde_json::from_str(&req_raw).map_err(|e| format!("应用参数格式错误：{e}"))?;
        upsert_app(&dir, req).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeRemoveApp<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    package_name: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let pkg = read_jstring(env, &package_name)?;
        remove_app(&dir, &pkg).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeRestoreApp<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    tracked_app_json: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let app_raw = read_jstring(env, &tracked_app_json)?;
        let app: TrackedApp =
            serde_json::from_str(&app_raw).map_err(|e| format!("恢复数据格式错误：{e}"))?;
        restore_app(&dir, app).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeTogglePin<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    package_name: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let pkg = read_jstring(env, &package_name)?;
        toggle_pin(&dir, &pkg).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeMoveApp<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    package_name: JString<'local>,
    move_up: jboolean,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let pkg = read_jstring(env, &package_name)?;
        move_app(&dir, &pkg, move_up == JNI_TRUE).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeDetectUrlSource<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_url: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let raw = read_optional_jstring(env, &raw_url)?.unwrap_or_default();
        Ok(detect_update_source(&raw))
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeCheckUpdates<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    installed_json: JString<'local>,
    optional_package_name: JString<'local>,
    search_query: JString<'local>,
    sort_mode: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let inst_raw = read_jstring(env, &installed_json)?;
        let opt_pkg = read_optional_jstring(env, &optional_package_name)?;
        let query = read_optional_jstring(env, &search_query)?.unwrap_or_default();
        let mode_raw = read_optional_jstring(env, &sort_mode)?.unwrap_or_default();

        let installed: Vec<InstalledAppSnapshot> = serde_json::from_str(&inst_raw)
            .map_err(|e| format!("已装应用数据格式错误：{e}"))?;

        check_updates_and_build_shelf(
            &dir,
            &installed,
            opt_pkg.as_deref(),
            &query,
            parse_sort_mode(&mode_raw),
        )
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeExportBackup<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        export_backup_json(&dir).map_err(|e| e.to_string())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_verdeck_app_core_VerDeckEngine_nativeImportBackup<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
    backup_json: JString<'local>,
    replace_existing: jboolean,
) -> jstring {
    run_guarded(&mut env, |env| {
        let dir = read_jstring(env, &data_dir)?;
        let json = read_jstring(env, &backup_json)?;
        import_backup_json(&dir, &json, replace_existing == JNI_TRUE).map_err(|e| e.to_string())
    })
}
