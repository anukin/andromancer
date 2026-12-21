#include "llama.h"
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
constexpr int prompt_limit = 896;
constexpr int answer_limit = 128;

// Reserve the full output allowance, including when replaying a trusted prefix.
// Match llama.cpp's largest KV alignment to avoid rounding the allocation twice.
constexpr unsigned context_capacity(int prompt_tokens) {
    return (prompt_tokens + answer_limit + 255) / 256 * 256;
}
static_assert(context_capacity(1) == 256 && context_capacity(128) == 256);
static_assert(context_capacity(129) == 512 && context_capacity(384) == 512);
static_assert(context_capacity(385) == 768 && context_capacity(640) == 768);
static_assert(context_capacity(641) == 1024 && context_capacity(prompt_limit) == 1024);
struct Run {
    jlong id;
    Clock::time_point deadline;
};
std::atomic<jlong> cancelled{0};
std::once_flag initialized;

// One bounded, in-process sequence containing only a trusted system template.
// No file mapping, user input, generated token, sampler, or live context is retained.
struct Instructions {
    jlong generation = 0;
    std::vector<llama_token> tokens;
    std::vector<uint8_t> state;
};
constexpr size_t max_instruction_bytes = 64 * 1024 * 1024;
std::mutex engine;
Instructions instructions;

bool stopped(void * state) {
    const auto & run = *static_cast<Run *>(state);
    return cancelled.load() == run.id || Clock::now() >= run.deadline;
}

jbyteArray incomplete(JNIEnv * env, const Run & run) {
    if (!env->ExceptionCheck() && Clock::now() >= run.deadline) {
        auto error = env->FindClass("java/lang/IllegalArgumentException");
        if (error) env->ThrowNew(error, "The model reached its 50-second limit. Try a sample design or On device.");
    }
    return nullptr;
}

std::string bytes(JNIEnv * env, jbyteArray array) {
    const auto n = env->GetArrayLength(array);
    std::string s(n, '\0');
    env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte *>(s.data()));
    return s;
}
}

extern "C" JNIEXPORT void JNICALL
Java_dev_andromancer_launcher_LocalInference_cancel(JNIEnv *, jobject, jlong id) {
    auto previous = cancelled.load();
    while (previous < id && !cancelled.compare_exchange_weak(previous, id)) {}
}

extern "C" JNIEXPORT void JNICALL
Java_dev_andromancer_launcher_LocalInference_releaseInstructions(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(engine);
    instructions = {};
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_andromancer_launcher_LocalInference_cachedTokens(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> guard(engine);
    return static_cast<jint>(instructions.tokens.size());
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_andromancer_launcher_LocalInference_engineVersion(JNIEnv *, jobject) {
    return 3;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_andromancer_launcher_LocalInference_generateChecked(
    JNIEnv * env, jobject, jlong id, jint fd, jlong generation, jbyteArray prompt, jbyteArray grammar,
    jbyteArray fixed
) try {
    std::lock_guard<std::mutex> guard(engine);
    if (fd < 0 || generation <= 0) return nullptr;
    Run run{id, Clock::now() + std::chrono::seconds(50)};
    std::call_once(initialized, [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
    });
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    const auto path = "/proc/self/fd/" + std::to_string(fd);
    mp.progress_callback = [](float, void * ptr) { return !stopped(ptr); };
    mp.progress_callback_user_data = &run;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(path.c_str(), mp), llama_model_free);
    if (!model || stopped(&run)) return incomplete(env, run);
    auto vocab = llama_model_get_vocab(model.get());
    const auto input = bytes(env, prompt);
    std::vector<llama_token> tokens(prompt_limit);
    const int n = llama_tokenize(vocab, input.data(), input.size(), tokens.data(), tokens.size(), true, true);
    if (n <= 0 || stopped(&run)) return incomplete(env, run);

    auto cp = llama_context_default_params();
    cp.n_ctx = context_capacity(n);
    cp.n_batch = std::min<unsigned>(prompt_limit, cp.n_ctx);
    cp.n_ubatch = 128;
    cp.n_threads = 3;
    // Use a fourth worker for prompts spanning multiple microbatches.
    // Decoding and single-microbatch prompts continue to use three.
    cp.n_threads_batch = n > static_cast<int>(cp.n_ubatch) &&
        std::thread::hardware_concurrency() >= 4 ? 4 : cp.n_threads;
    cp.abort_callback = stopped;
    cp.abort_callback_data = &run;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(), cp), llama_free);
    if (!ctx || stopped(&run)) return incomplete(env, run);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    auto rules = llama_sampler_init_grammar(vocab, bytes(env, grammar).c_str(), "root");
    if (!rules) return nullptr;
    llama_sampler_chain_add(sampler.get(), rules);
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());

    int consumed = 0;
    const auto prefix = bytes(env, fixed);
    if (!prefix.empty() && input.size() > prefix.size() && input.compare(0, prefix.size(), prefix) == 0) {
        std::vector<llama_token> fixed_tokens(512);
        const int k = llama_tokenize(vocab, prefix.data(), prefix.size(), fixed_tokens.data(), fixed_tokens.size(), true, true);
        // A tokenizer can merge characters at the boundary. Reuse only an exact token prefix.
        if (k > 0 && k < n && std::equal(fixed_tokens.begin(), fixed_tokens.begin() + k, tokens.begin())) {
            fixed_tokens.resize(k);
            if (instructions.generation == generation && instructions.tokens == fixed_tokens &&
                    !instructions.state.empty()) {
                const auto restored = llama_state_seq_set_data(ctx.get(), instructions.state.data(),
                    instructions.state.size(), 0);
                if (restored != instructions.state.size()) return nullptr;
            } else {
                instructions = {};
                auto head = llama_batch_get_one(fixed_tokens.data(), k);
                if (stopped(&run) || llama_decode(ctx.get(), head) != 0 || stopped(&run)) return incomplete(env, run);
                // Take the snapshot before the suffix containing any private input enters the context.
                const auto size = llama_state_seq_get_size(ctx.get(), 0);
                if (size > 0 && size <= max_instruction_bytes) {
                    std::vector<uint8_t> state(size);
                    if (llama_state_seq_get_data(ctx.get(), state.data(), size, 0) == size) {
                        instructions = {generation, std::move(fixed_tokens), std::move(state)};
                    }
                }
            }
            consumed = k;
        }
    }
    if (consumed == 0) instructions = {};
    auto batch = llama_batch_get_one(tokens.data() + consumed, n - consumed);
    llama_token token;
    std::string result;
    for (int i = 0; i < answer_limit; ++i) {
        if (stopped(&run) || llama_decode(ctx.get(), batch) != 0 || stopped(&run)) return incomplete(env, run);
        token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) {
            auto out = env->NewByteArray(result.size());
            if (out) env->SetByteArrayRegion(out, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
            return out;
        }
        char buffer[256];
        const int size = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
        if (size <= 0 || result.size() + size > 4096) return nullptr;
        result.append(buffer, size);
        batch = llama_batch_get_one(&token, 1);
    }
    return nullptr;
} catch (...) {
    return nullptr;
}
