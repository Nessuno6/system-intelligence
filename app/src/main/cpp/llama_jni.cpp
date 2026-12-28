#include <jni.h>
#include <android/log.h>
#include "llama.h"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "SiLlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct LlamaHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    bool uses_thinking_template = false;
    int32_t n_ctx = 512;
};

static void batch_set_tokens(
    llama_batch_ext * batch,
    const llama_token * tokens,
    int32_t n_tokens,
    llama_pos pos_0
) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos_0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_tokens - 1, true);
}

static std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (!jstr) return {};
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

static bool has_prefix_or_contains(const char * haystack, const char * needle) {
    return haystack != nullptr && needle != nullptr && std::strstr(haystack, needle) != nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_nessuno6_systemintelligence_npu_PersonalReplyGgufEngine_nativeLoadModel(
    JNIEnv * env,
    jobject /* thiz */,
    jstring jModelPath,
    jint nCtx,
    jint nThreads
) {
    const std::string model_path = jstring_to_utf8(env, jModelPath);
    if (model_path.empty()) {
        LOGE("nativeLoadModel: empty model path");
        return 0L;
    }

    llama_backend_init();

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0; // CPU arm64 NEON/dotprod for predictable low RAM in IME/SI

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model) {
        LOGE("nativeLoadModel: failed to load GGUF from %s", model_path.c_str());
        return 0L;
    }

    const int32_t safe_ctx = std::max<int32_t>(256, std::min<int32_t>(nCtx, 2048));
    const int32_t safe_threads = std::max<int32_t>(1, std::min<int32_t>(nThreads, 8));

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(safe_ctx);
    cparams.n_batch = static_cast<uint32_t>(safe_ctx);
    cparams.n_threads = safe_threads;
    cparams.n_threads_batch = safe_threads;
    cparams.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        LOGE("nativeLoadModel: llama_init_from_model failed");
        llama_model_free(model);
        return 0L;
    }

    auto * handle = new LlamaHandle();
    handle->model = model;
    handle->ctx = ctx;
    handle->n_ctx = safe_ctx;

    const char * tmpl = llama_model_chat_template(model, nullptr);
    handle->uses_thinking_template =
        has_prefix_or_contains(tmpl, "enable_thinking") ||
        has_prefix_or_contains(tmpl, "<think>");

    LOGI("nativeLoadModel: loaded GGUF (n_ctx=%d, threads=%d, thinking_tmpl=%d)",
         safe_ctx, safe_threads, handle->uses_thinking_template ? 1 : 0);

    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT jboolean JNICALL
Java_com_nessuno6_systemintelligence_npu_PersonalReplyGgufEngine_nativeUsesThinkingTemplate(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handlePtr
) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (!handle) return JNI_FALSE;
    return handle->uses_thinking_template ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_nessuno6_systemintelligence_npu_PersonalReplyGgufEngine_nativeGenerateCandidatesBytes(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handlePtr,
    jstring jPrompt,
    jint numCandidates,
    jint maxNewTokens,
    jfloat temperature,
    jfloat topP,
    jint baseSeed
) {
    jclass byteArrayClass = env->FindClass("[B");
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (!handle || !handle->model || !handle->ctx) {
        return env->NewObjectArray(0, byteArrayClass, nullptr);
    }

    const std::string prompt = jstring_to_utf8(env, jPrompt);
    if (prompt.empty()) {
        return env->NewObjectArray(0, byteArrayClass, nullptr);
    }

    const llama_vocab * vocab = llama_model_get_vocab(handle->model);
    const int32_t max_tokens_out = std::max<int32_t>(8, std::min<int32_t>(maxNewTokens, 128));
    const int32_t n_cands = std::max<int32_t>(1, std::min<int32_t>(numCandidates, 5));

    // Tokenize prompt (parse_special=true so <|im_start|>, <|im_end|>, <think> tokenize cleanly)
    const int32_t n_prompt_needed = -llama_tokenize(
        vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, false, true
    );
    if (n_prompt_needed <= 0) {
        LOGE("nativeGenerateCandidates: prompt tokenization failed (%d)", n_prompt_needed);
        return env->NewObjectArray(0, byteArrayClass, nullptr);
    }

    std::vector<llama_token> prompt_tokens(static_cast<size_t>(n_prompt_needed));
    if (llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(),
            static_cast<int32_t>(prompt_tokens.size()),
            false,
            true) < 0) {
        LOGE("nativeGenerateCandidates: tokenize fill failed");
        return env->NewObjectArray(0, byteArrayClass, nullptr);
    }

    const int32_t max_prompt_len = handle->n_ctx - max_tokens_out - 4;
    if (static_cast<int32_t>(prompt_tokens.size()) > max_prompt_len) {
        if (max_prompt_len <= 16) {
            return env->NewObjectArray(0, byteArrayClass, nullptr);
        }
        // Keep the most recent tokens if prompt exceeded context
        prompt_tokens.erase(
            prompt_tokens.begin(),
            prompt_tokens.end() - max_prompt_len
        );
    }

    const int32_t n_prompt = static_cast<int32_t>(prompt_tokens.size());
    llama_memory_t mem = llama_get_memory(handle->ctx);
    llama_batch_ext * batch = llama_batch_ext_init(handle->ctx);

    // Prefill prompt once into KV cache
    llama_memory_clear(mem, true);
    batch_set_tokens(batch, prompt_tokens.data(), n_prompt, 0);
    if (llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
        LOGE("nativeGenerateCandidates: prompt prefill failed");
        llama_batch_ext_free(batch);
        return env->NewObjectArray(0, byteArrayClass, nullptr);
    }

    std::vector<std::string> results;
    results.reserve(static_cast<size_t>(n_cands));

    for (int32_t c = 0; c < n_cands; ++c) {
        if (c > 0) {
            // Keep prompt prefix KV [0 .. n_prompt-2] cached and re-eval just last prompt token
            bool partial_ok = (n_prompt > 1) && llama_memory_seq_rm(mem, 0, n_prompt - 1, -1);
            if (partial_ok) {
                batch_set_tokens(batch, &prompt_tokens[n_prompt - 1], 1, n_prompt - 1);
                if (llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                    partial_ok = false;
                }
            }
            if (!partial_ok) {
                // Full prefill fallback (e.g. hybrid SSM architectures)
                llama_memory_clear(mem, true);
                batch_set_tokens(batch, prompt_tokens.data(), n_prompt, 0);
                if (llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                    LOGW("nativeGenerateCandidates: re-prefill failed on candidate %d", c);
                    break;
                }
            }
        }

        auto sparams = llama_sampler_chain_default_params();
        sparams.no_perf = true;
        llama_sampler * smpl = llama_sampler_chain_init(sparams);
        // Repetition penalty + min_p prevent grammar errors, nonsense tokens, and rambling loops
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.12f, 0.0f, 0.0f));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.08f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        const uint32_t seed = static_cast<uint32_t>(baseSeed) + static_cast<uint32_t>(c * 9973 + 17);
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed));

        std::string generated;
        int32_t cur_pos = n_prompt;

        for (int32_t step = 0; step < max_tokens_out; ++step) {
            const llama_token tok = llama_sampler_sample(smpl, handle->ctx, -1);
            if (llama_vocab_is_eog(vocab, tok)) {
                break;
            }

            char buf[256];
            const int32_t n_piece = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
            if (n_piece > 0) {
                generated.append(buf, static_cast<size_t>(n_piece));
                if (generated.find("<|im_end|>") != std::string::npos ||
                    generated.find("<|im_start|>") != std::string::npos ||
                    generated.find("<|endoftext|>") != std::string::npos ||
                    generated.find("\n\n") != std::string::npos) {
                    break;
                }
            }

            batch_set_tokens(batch, &tok, 1, cur_pos);
            if (llama_process(handle->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                LOGW("nativeGenerateCandidates: decode failed at step %d", step);
                break;
            }
            cur_pos += 1;
        }

        llama_sampler_free(smpl);
        results.push_back(std::move(generated));
    }

    llama_batch_ext_free(batch);

    // Return raw UTF-8 byte[] arrays (safe for Italian accents & 4-byte emojis; avoids JNI Modified UTF-8 issues)
    jobjectArray jArr = env->NewObjectArray(static_cast<jsize>(results.size()), byteArrayClass, nullptr);
    for (jsize i = 0; i < static_cast<jsize>(results.size()); ++i) {
        const std::string & s = results[static_cast<size_t>(i)];
        jbyteArray jBytes = env->NewByteArray(static_cast<jsize>(s.size()));
        if (!s.empty()) {
            env->SetByteArrayRegion(jBytes, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
        }
        env->SetObjectArrayElement(jArr, i, jBytes);
        env->DeleteLocalRef(jBytes);
    }
    return jArr;
}

JNIEXPORT void JNICALL
Java_com_nessuno6_systemintelligence_npu_PersonalReplyGgufEngine_nativeFreeModel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handlePtr
) {
    auto * handle = reinterpret_cast<LlamaHandle *>(handlePtr);
    if (!handle) return;
    if (handle->ctx) {
        llama_free(handle->ctx);
        handle->ctx = nullptr;
    }
    if (handle->model) {
        llama_model_free(handle->model);
        handle->model = nullptr;
    }
    delete handle;
    LOGI("nativeFreeModel: unloaded personal GGUF model");
}

} // extern "C"
