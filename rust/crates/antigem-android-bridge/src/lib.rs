//! JNI boundary between the Android application and AntiGem's portable Rust core.
//!
//! Keep Android-specific JNI code in this crate. Domain decisions live in their existing
//! Rust crates so they remain testable on desktop and other platforms.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};
use token_intelligence::{
    evaluate_context_window, ContextWindowDecision, ModelContextWindow, RequestEnvelope,
    UnknownLimitPolicy,
};

fn evaluate_context_window_json(
    context_json: &str,
    request_json: &str,
    allow_unknown: bool,
) -> Result<Value, String> {
    let context: ModelContextWindow =
        serde_json::from_str(context_json).map_err(|error| format!("invalid context: {error}"))?;
    let request: RequestEnvelope =
        serde_json::from_str(request_json).map_err(|error| format!("invalid request: {error}"))?;
    let policy = if allow_unknown {
        UnknownLimitPolicy::AllowWithWarning
    } else {
        UnknownLimitPolicy::Pause
    };

    let decision = evaluate_context_window(&context, request, policy);
    Ok(match decision {
        ContextWindowDecision::Allow => json!({"decision": "allow"}),
        ContextWindowDecision::ReduceInput { max_input_tokens } => {
            json!({"decision": "reduce_input", "max_input_tokens": max_input_tokens})
        }
        ContextWindowDecision::ReduceOutput { max_output_tokens } => {
            json!({"decision": "reduce_output", "max_output_tokens": max_output_tokens})
        }
        ContextWindowDecision::AllowWithUnknownLimit => {
            json!({"decision": "allow_with_unknown_limit", "warning": "model context limit is unknown"})
        }
        ContextWindowDecision::PauseForUnknownLimit => {
            json!({"decision": "pause_unknown_limit", "reason": "model context limit is unknown"})
        }
    })
}

fn to_java_string(env: &mut JNIEnv<'_>, value: String) -> jstring {
    env.new_string(value)
        .map(|string| string.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_rust_NativeRuntimeBridge_nativeRuntimeInfo(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    to_java_string(
        &mut env,
        json!({
            "runtime": "antigem-rust",
            "bridge_version": env!("CARGO_PKG_VERSION"),
            "features": ["context_window_evaluation", "token_intelligence"]
        })
        .to_string(),
    )
}

#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_rust_NativeRuntimeBridge_nativeEvaluateContextWindow(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    context_json: JString<'_>,
    request_json: JString<'_>,
    allow_unknown: jboolean,
) -> jstring {
    let context = match env.get_string(&context_json) {
        Ok(value) => value.to_string_lossy().into_owned(),
        Err(error) => {
            return to_java_string(
                &mut env,
                json!({"error": format!("context JNI error: {error}")}).to_string(),
            )
        }
    };
    let request = match env.get_string(&request_json) {
        Ok(value) => value.to_string_lossy().into_owned(),
        Err(error) => {
            return to_java_string(
                &mut env,
                json!({"error": format!("request JNI error: {error}")}).to_string(),
            )
        }
    };

    let result = evaluate_context_window_json(&context, &request, allow_unknown != 0)
        .unwrap_or_else(|error| json!({"error": error}));
    to_java_string(&mut env, result.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn evaluates_context_window_using_the_existing_domain_engine() {
        let context = json!({
            "provider_id": "test-provider",
            "model_id": "test-model",
            "max_input_tokens": 1000,
            "max_output_tokens": 200,
            "source": "provider_reported",
            "observed_at_ms": 1
        });
        let request = json!({
            "input_tokens": 1200,
            "output_tokens": 100,
            "request_count": 1,
            "estimated_cost_micros_usd": null
        });
        let result =
            evaluate_context_window_json(&context.to_string(), &request.to_string(), false)
                .expect("valid context evaluation");
        assert_eq!(result["decision"], "reduce_input");
        assert_eq!(result["max_input_tokens"], 1000);
    }

    #[test]
    fn unknown_context_limit_pauses_by_default() {
        let context = json!({
            "provider_id": "test-provider",
            "model_id": "unknown-model",
            "max_input_tokens": null,
            "max_output_tokens": null,
            "source": "unknown",
            "observed_at_ms": 1
        });
        let request = json!({
            "input_tokens": 10,
            "output_tokens": 10,
            "request_count": 1,
            "estimated_cost_micros_usd": null
        });
        let result =
            evaluate_context_window_json(&context.to_string(), &request.to_string(), false)
                .expect("valid context evaluation");
        assert_eq!(result["decision"], "pause_unknown_limit");
    }

    #[test]
    fn malformed_input_returns_an_error_instead_of_panicking() {
        let result = evaluate_context_window_json("{", "{}", false);
        assert!(result.is_err());
    }
}
