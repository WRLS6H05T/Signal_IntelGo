#include "speaker.h"

namespace speaker {

bool init() { return false; }
void powerDown() {}
bool ready() { return false; }
void setVolume(uint8_t percent) { (void)percent; }
uint8_t volume() { return 0; }
void silence() {}
bool writeFrames(const int16_t* pcm, size_t frames) {
    (void)pcm;
    (void)frames;
    return false;
}
void beepStart() {}
void beepAlert() {}

}  // namespace speaker
