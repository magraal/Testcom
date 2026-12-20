#include "engine/audio/ue1_audio.hpp"
#include "engine/common/log.hpp"

#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <cmath>
#include <vector>

namespace enforcer {

namespace {
SLObjectItf engine_object = nullptr;
SLEngineItf engine_engine = nullptr;
SLObjectItf output_mix_object = nullptr;
SLObjectItf player_object = nullptr;
SLPlayItf player_play = nullptr;
SLAndroidSimpleBufferQueueItf player_buffer_queue = nullptr;

constexpr int kSampleRateHz = 22050;
constexpr int kBufferFrames = 2048;
std::int16_t audio_buffer[kBufferFrames * 2];
int audio_phase = 0;
int active_effect_frames = 0;
float active_freq = 440.0f;
float active_vol = 1.0f;

void sl_buffer_queue_callback(SLAndroidSimpleBufferQueueItf bq, void* context) {
    if (active_effect_frames <= 0) {
        for (int i = 0; i < kBufferFrames * 2; ++i) {
            audio_buffer[i] = 0;
        }
    } else {
        for (int i = 0; i < kBufferFrames; ++i) {
            float t = static_cast<float>(audio_phase++) / static_cast<float>(kSampleRateHz);
            float env = static_cast<float>(active_effect_frames) / 2205.0f;
            if (env > 1.0f) env = 1.0f;
            float sample = std::sin(t * active_freq * 6.28318f) * 16383.0f * active_vol * env;
            std::int16_t val = static_cast<std::int16_t>(sample);
            audio_buffer[i * 2] = val;     // Left
            audio_buffer[i * 2 + 1] = val; // Right
            active_effect_frames--;
        }
    }
    (*bq)->Enqueue(bq, audio_buffer, sizeof(audio_buffer));
}
} // namespace

bool Ue1Audio::init() {
    if (initialized_) return true;

    SLresult result;
    result = slCreateEngine(&engine_object, 0, nullptr, 0, nullptr, nullptr);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*engine_object)->Realize(engine_object, SL_BOOLEAN_FALSE);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*engine_object)->GetInterface(engine_object, SL_IID_ENGINE, &engine_engine);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*engine_engine)->CreateOutputMix(engine_engine, &output_mix_object, 0, nullptr, nullptr);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*output_mix_object)->Realize(output_mix_object, SL_BOOLEAN_FALSE);
    if (result != SL_RESULT_SUCCESS) return false;

    SLDataLocator_AndroidSimpleBufferQueue loc_bufq = {
        SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
        2
    };
    SLDataFormat_PCM format_pcm = {
        SL_DATAFORMAT_PCM,
        2,
        SL_SAMPLINGRATE_22_05,
        SL_PCMSAMPLEFORMAT_FIXED_16,
        SL_PCMSAMPLEFORMAT_FIXED_16,
        SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT,
        SL_BYTEORDER_LITTLEENDIAN
    };

    SLDataSource audio_src = {&loc_bufq, &format_pcm};
    SLDataLocator_OutputMix loc_outmix = {SL_DATALOCATOR_OUTPUTMIX, output_mix_object};
    SLDataSink audio_snk = {&loc_outmix, nullptr};

    const SLInterfaceID ids[] = {SL_IID_BUFFERQUEUE};
    const SLboolean req[] = {SL_BOOLEAN_TRUE};

    result = (*engine_engine)->CreateAudioPlayer(
        engine_engine,
        &player_object,
        &audio_src,
        &audio_snk,
        1,
        ids,
        req
    );
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*player_object)->Realize(player_object, SL_BOOLEAN_FALSE);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*player_object)->GetInterface(player_object, SL_IID_PLAY, &player_play);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*player_object)->GetInterface(player_object, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &player_buffer_queue);
    if (result != SL_RESULT_SUCCESS) return false;

    result = (*player_buffer_queue)->RegisterCallback(player_buffer_queue, sl_buffer_queue_callback, nullptr);
    if (result != SL_RESULT_SUCCESS) return false;

    // Prime queue and start playing
    for (int i = 0; i < kBufferFrames * 2; ++i) {
        audio_buffer[i] = 0;
    }
    (*player_buffer_queue)->Enqueue(player_buffer_queue, audio_buffer, sizeof(audio_buffer));

    result = (*player_play)->SetPlayState(player_play, SL_PLAYSTATE_PLAYING);
    if (result != SL_RESULT_SUCCESS) return false;

    initialized_ = true;
    LOGI("Ue1Audio initialized successfully via OpenSL ES.");
    return true;
}

void Ue1Audio::shutdown() {
    if (!initialized_) return;
    if (player_play) {
        (*player_play)->SetPlayState(player_play, SL_PLAYSTATE_STOPPED);
        player_play = nullptr;
    }
    if (player_object) {
        (*player_object)->Destroy(player_object);
        player_object = nullptr;
        player_buffer_queue = nullptr;
    }
    if (output_mix_object) {
        (*output_mix_object)->Destroy(output_mix_object);
        output_mix_object = nullptr;
    }
    if (engine_object) {
        (*engine_object)->Destroy(engine_object);
        engine_object = nullptr;
        engine_engine = nullptr;
    }
    initialized_ = false;
}

void Ue1Audio::play_sfx(std::string_view sound_name, float volume) {
    if (!initialized_) return;
    active_vol = volume;
    if (sound_name.find("Fire") != std::string_view::npos || sound_name.find("Shot") != std::string_view::npos) {
        active_freq = 180.0f;
        active_effect_frames = 2200;
    } else if (sound_name.find("Jump") != std::string_view::npos) {
        active_freq = 320.0f;
        active_effect_frames = 1500;
    } else if (sound_name.find("Hit") != std::string_view::npos) {
        active_freq = 110.0f;
        active_effect_frames = 1800;
    } else {
        active_freq = 440.0f;
        active_effect_frames = 1000;
    }
}

void Ue1Audio::play_weapon_fire() {
    play_sfx("Fire", 1.0f);
}

void Ue1Audio::play_jump() {
    play_sfx("Jump", 0.8f);
}

void Ue1Audio::play_impact() {
    play_sfx("Hit", 0.9f);
}

void Ue1Audio::play_ui_click() {
    play_sfx("Click", 0.5f);
}

Ue1Audio& get_audio_system() {
    static Ue1Audio instance;
    return instance;
}

} // namespace enforcer
