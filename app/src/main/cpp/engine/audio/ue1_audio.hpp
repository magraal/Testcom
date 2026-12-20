#pragma once

#include <cstdint>
#include <string_view>

namespace enforcer {

class Ue1Audio {
public:
    bool init();
    void shutdown();

    void play_sfx(std::string_view sound_name, float volume = 1.0f);
    void play_weapon_fire();
    void play_jump();
    void play_impact();
    void play_ui_click();

private:
    bool initialized_ = false;
};

Ue1Audio& get_audio_system();

} // namespace enforcer
