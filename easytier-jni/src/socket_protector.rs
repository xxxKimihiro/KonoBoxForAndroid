use std::io;
use std::sync::Arc;

use async_trait::async_trait;
use easytier::socket_protector::{NativeSocketProtector, set_native_socket_protector};
use jni::JNIEnv;
use jni::objects::{GlobalRef, JClass, JObject, JValue};
use jni::sys::jint;

use crate::error::throw_exception;

struct JniSocketProtector {
    java_vm: jni::JavaVM,
    callback: GlobalRef,
}

#[async_trait]
impl NativeSocketProtector for JniSocketProtector {
    async fn protect(&self, socket_handle: u64) -> io::Result<()> {
        let fd = i32::try_from(socket_handle).map_err(|_| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("Invalid socket fd: {}", socket_handle),
            )
        })?;
        let mut env = self
            .java_vm
            .attach_current_thread_as_daemon()
            .map_err(|e| {
                io::Error::other(format!(
                    "Failed to attach JVM thread for socket protection: {:?}",
                    e
                ))
            })?;
        let result = env.call_method(
            self.callback.as_obj(),
            "protect",
            "(I)Z",
            &[JValue::Int(fd)],
        );
        match result {
            Ok(val) => match val.z() {
                Ok(true) => Ok(()),
                Ok(false) => Err(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    format!("VpnService.protect({}) returned false", fd),
                )),
                Err(e) => Err(io::Error::other(format!(
                    "Invalid boolean result from protect({}): {:?}",
                    fd, e
                ))),
            },
            Err(e) => {
                if let Ok(true) = env.exception_check() {
                    let _ = env.exception_clear();
                }
                Err(io::Error::other(format!(
                    "JNI protect({}) threw exception: {:?}",
                    fd, e
                )))
            }
        }
    }
}

pub(crate) fn set_socket_protector_jni(
    mut env: JNIEnv,
    _class: JClass,
    callback: JObject,
) -> jint {
    if callback.is_null() {
        set_native_socket_protector(None);
        return 0;
    }

    let java_vm = match env.get_java_vm() {
        Ok(vm) => vm,
        Err(e) => {
            throw_exception(&mut env, &format!("Failed to get JavaVM: {:?}", e));
            return -1;
        }
    };
    let global_ref = match env.new_global_ref(callback) {
        Ok(r) => r,
        Err(e) => {
            throw_exception(
                &mut env,
                &format!("Failed to create socket protector global ref: {:?}", e),
            );
            return -1;
        }
    };

    set_native_socket_protector(Some(Arc::new(JniSocketProtector {
        java_vm,
        callback: global_ref,
    })));
    0
}
