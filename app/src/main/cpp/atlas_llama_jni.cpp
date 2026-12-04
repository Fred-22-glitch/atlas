#include <jni.h>
#include <android/log.h>
#include <llama.h>

#include <algorithm>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "AtlasLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backend_init_once;

struct AtlasLlamaHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int32_t n_batch = 512;
};

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (jstr == nullptr) return "";
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::string format_chat_prompt(
    const llama_model * model,
    const std::string & system_prompt,
    const std::string & user_prompt
) {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl == nullptr || std::strlen(tmpl) == 0) {
        tmpl = "chatml";
    }

    std::vector<llama_chat_message> messages;
    if (!system_prompt.empty()) {
        messages.push_back({"system", system_prompt.c_str()});
    }
    messages.push_back({"user", user_prompt.c_str()});

    int32_t approx_size = static_cast<int32_t>((system_prompt.size() + user_prompt.size()) * 2 + 256);
    std::vector<char> formatted(static_cast<size_t>(approx_size));

    int32_t res = llama_chat_apply_template(
        tmpl,
        messages.data(),
        messages.size(),
        true,
        formatted.data(),
        static_cast<int32_t>(formatted.size())
    );

    if (res > static_cast<int32_t>(formatted.size())) {
        formatted.resize(static_cast<size_t>(res) + 1);
        res = llama_chat_apply_template(
            tmpl,
            messages.data(),
            messages.size(),
            true,
            formatted.data(),
            static_cast<int32_t>(formatted.size())
        );
    }

    if (res > 0) {
        std::string out(formatted.data(), static_cast<size_t>(res));
        // Prefill vazio de <think> para desativar raciocínio lento no Qwen3 quando /no_think está presente.
        if (user_prompt.find("/no_think") != std::string::npos &&
            out.find("<|im_start|>assistant") != std::string::npos &&
            out.find("<think>") == std::string::npos) {
            out += "<think>\n\n</think>\n\n";
        }
        return out;
    }

    // Fallback ChatML direto (padrão da família Qwen)
    std::string fallback;
    if (!system_prompt.empty()) {
        fallback += "<|im_start|>system\n" + system_prompt + "<|im_end|>\n";
    }
    fallback += "<|im_start|>user\n" + user_prompt + "<|im_end|>\n<|im_start|>assistant\n";
    if (user_prompt.find("/no_think") != std::string::npos) {
        fallback += "<think>\n\n</think>\n\n";
    }
    return fallback;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_alfredo_atlas_llm_LlamaNativeBridge_nativeVersionInfo(
    JNIEnv * env,
    jobject /* thiz */
) {
    return env->NewStringUTF("llama.cpp arm64-v8a (Atlas JNI)");
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_alfredo_atlas_llm_LlamaNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jobject /* thiz */,
    jstring modelPath,
    jint contextSize,
    jint threads
) {
    std::call_once(g_backend_init_once, []() {
        llama_backend_init();
    });

    const std::string path = jstring_to_utf8(env, modelPath);
    if (path.empty()) {
        LOGE("Caminho do modelo vazio.");
        return 0L;
    }

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;

    llama_model * model = llama_model_load_from_file(path.c_str(), model_params);
    if (model == nullptr) {
        LOGE("Falha ao carregar modelo GGUF: %s", path.c_str());
        return 0L;
    }

    const int32_t safe_ctx = std::clamp(static_cast<int32_t>(contextSize), 512, 4096);
    const int32_t safe_threads = std::clamp(static_cast<int32_t>(threads), 1, 8);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(safe_ctx);
    ctx_params.n_batch = 512;
    ctx_params.n_threads = safe_threads;
    ctx_params.n_threads_batch = safe_threads;

    llama_context * ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        LOGE("Falha ao inicializar contexto llama.");
        llama_model_free(model);
        return 0L;
    }

    auto * handle = new AtlasLlamaHandle();
    handle->model = model;
    handle->ctx = ctx;
    handle->n_batch = static_cast<int32_t>(ctx_params.n_batch);

    LOGI("Modelo carregado com sucesso (ctx=%d, threads=%d).", safe_ctx, safe_threads);
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_alfredo_atlas_llm_LlamaNativeBridge_nativeComplete(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handlePtr,
    jstring systemPrompt,
    jstring userPrompt,
    jstring grammarStr,
    jint maxTokens,
    jfloat temperature
) {
    if (handlePtr == 0L) return nullptr;
    auto * handle = reinterpret_cast<AtlasLlamaHandle *>(handlePtr);
    if (handle->model == nullptr || handle->ctx == nullptr) return nullptr;

    const std::string sys = jstring_to_utf8(env, systemPrompt);
    const std::string usr = jstring_to_utf8(env, userPrompt);
    const std::string grammar = jstring_to_utf8(env, grammarStr);

    const llama_vocab * vocab = llama_model_get_vocab(handle->model);
    if (vocab == nullptr) return nullptr;

    // Limpa KV cache para cada inferência independente.
    llama_memory_t mem = llama_get_memory(handle->ctx);
    if (mem != nullptr) {
        llama_memory_clear(mem, true);
    }

    const std::string prompt = format_chat_prompt(handle->model, sys, usr);

    int32_t n_prompt = -llama_tokenize(
        vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        nullptr,
        0,
        true,
        true
    );
    if (n_prompt <= 0) {
        LOGE("Falha ao tokenizar prompt.");
        return nullptr;
    }

    std::vector<llama_token> prompt_tokens(static_cast<size_t>(n_prompt));
    if (llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            prompt_tokens.data(),
            n_prompt,
            true,
            true) < 0) {
        LOGE("Falha ao preencher tokens do prompt.");
        return nullptr;
    }

    // Decodifica prompt em lotes compatíveis com n_batch.
    for (int32_t offset = 0; offset < n_prompt; offset += handle->n_batch) {
        int32_t chunk = std::min(handle->n_batch, n_prompt - offset);
        llama_batch batch = llama_batch_get_one(prompt_tokens.data() + offset, chunk);
        if (llama_decode(handle->ctx, batch) != 0) {
            LOGE("Erro ao decodificar lote do prompt.");
            return nullptr;
        }
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    if (!grammar.empty()) {
        llama_sampler * gbnf = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (gbnf != nullptr) {
            llama_sampler_chain_add(smpl, gbnf);
        } else {
            LOGE("Gramática GBNF inválida; seguindo sem gramática.");
        }
    }

    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.90f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    const int32_t safe_max_tokens = std::clamp(static_cast<int32_t>(maxTokens), 16, 768);
    std::string output;
    output.reserve(512);

    for (int32_t i = 0; i < safe_max_tokens; ++i) {
        llama_token token = llama_sampler_sample(smpl, handle->ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) {
            break;
        }

        char piece_buf[256];
        int32_t n_piece = llama_token_to_piece(vocab, token, piece_buf, sizeof(piece_buf), 0, false);
        if (n_piece < 0) {
            std::vector<char> large_buf(static_cast<size_t>(-n_piece));
            n_piece = llama_token_to_piece(
                vocab, token, large_buf.data(), static_cast<int32_t>(large_buf.size()), 0, false
            );
            if (n_piece > 0) {
                output.append(large_buf.data(), static_cast<size_t>(n_piece));
            }
        } else if (n_piece > 0) {
            output.append(piece_buf, static_cast<size_t>(n_piece));
        }

        llama_batch next_batch = llama_batch_get_one(&token, 1);
        if (llama_decode(handle->ctx, next_batch) != 0) {
            LOGE("Erro ao decodificar token gerado %d.", i);
            break;
        }
    }

    llama_sampler_free(smpl);
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_alfredo_atlas_llm_LlamaNativeBridge_nativeUnloadModel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handlePtr
) {
    if (handlePtr == 0L) return;
    auto * handle = reinterpret_cast<AtlasLlamaHandle *>(handlePtr);
    if (handle->ctx != nullptr) {
        llama_free(handle->ctx);
        handle->ctx = nullptr;
    }
    if (handle->model != nullptr) {
        llama_model_free(handle->model);
        handle->model = nullptr;
    }
    delete handle;
    LOGI("Modelo descarregado da memória.");
}
