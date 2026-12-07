#include "textanim.h"
#include "numbers.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <iterator>
#include <numeric>

namespace am::textanim {
namespace {

bool Between(uint32_t c, uint32_t a, uint32_t b) { return c >= a && c <= b; }

bool Indic(uint32_t c) { return Between(c, 0x0900, 0x0DFF); }

bool Virama(uint32_t c) { return Indic(c) && (c & 0x7F) == 0x4D; }

bool Consonant(uint32_t c) { return Indic(c) && (Between(c & 0x7F, 0x15, 0x39) || Between(c & 0x7F, 0x58, 0x5F)); }

bool Extends(uint32_t c) {
    if (Indic(c)) {
        const uint32_t b = c & 0x7F;
        return b <= 0x03 || b == 0x3C || Between(b, 0x3E, 0x4F) || Between(b, 0x51, 0x57) || b == 0x62 || b == 0x63 ||
               c == 0x093A || c == 0x093B;
    }
    return Between(c, 0x0300, 0x036F) || Between(c, 0x0483, 0x0489) || Between(c, 0x0591, 0x05BD) || c == 0x05BF ||
           c == 0x05C1 || c == 0x05C2 || c == 0x05C4 || c == 0x05C5 || c == 0x05C7 || Between(c, 0x0610, 0x061A) ||
           Between(c, 0x064B, 0x065F) || c == 0x0670 || Between(c, 0x06D6, 0x06DC) || Between(c, 0x06DF, 0x06E4) ||
           c == 0x06E7 || c == 0x06E8 || Between(c, 0x06EA, 0x06ED) || c == 0x0E31 || Between(c, 0x0E34, 0x0E3A) ||
           Between(c, 0x0E47, 0x0E4E) || c == 0x0EB1 || Between(c, 0x0EB4, 0x0EBC) || Between(c, 0x0EC8, 0x0ECE) ||
           Between(c, 0x1160, 0x11FF) || Between(c, 0x1AB0, 0x1AFF) || Between(c, 0x1DC0, 0x1DFF) || c == 0x200C ||
           c == 0x200D || Between(c, 0x20D0, 0x20FF) || Between(c, 0x302A, 0x302F) || c == 0x3099 || c == 0x309A ||
           Between(c, 0xFE00, 0xFE0F) || Between(c, 0xFE20, 0xFE2F) || Between(c, 0x1F3FB, 0x1F3FF) ||
           Between(c, 0xE0020, 0xE007F) || Between(c, 0xE0100, 0xE01EF);
}

bool Regional(uint32_t c) { return Between(c, 0x1F1E6, 0x1F1FF); }

bool Digit(char c) { return c >= '0' && c <= '9'; }

bool Word(char c) { return Digit(c) || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (unsigned char)c >= 0x80; }

std::string Format(double v, int decimals, int separator) {
    char buffer[64];
    decimals = std::clamp(decimals, 0, 63);
    if (!std::isfinite(v)) v = std::isnan(v) ? 0 : std::copysign(1e15, v);
    snprintf(buffer, sizeof buffer, "%.*f", decimals, std::clamp(v, -1e15, 1e15));
    std::string s = buffer;
    if (s[0] == '-' && s.find_first_of("123456789") == std::string::npos) s.erase(0, 1);
    const bool negative = s[0] == '-';
    if (negative) s.erase(0, 1);
    const size_t point = s.find('.');
    std::string whole = s.substr(0, point), out;
    const char group = separator == 1 ? ',' : separator == 2 ? '.' : ' ';
    for (size_t i = 0; i < whole.size(); i++) {
        if (separator > 0 && i > 0 && (whole.size() - i) % 3 == 0) out += group;
        out += whole[i];
    }
    if (point != std::string::npos) out += (separator == 2 ? ',' : '.') + s.substr(point + 1);
    return negative ? "-" + out : out;
}

void AppendUtf8(std::string& s, uint32_t c) {
    if (c < 0x80) {
        s += (char)c;
    } else if (c < 0x800) {
        s += (char)(0xC0 | (c >> 6));
        s += (char)(0x80 | (c & 0x3F));
    } else if (c < 0x10000) {
        s += (char)(0xE0 | (c >> 12));
        s += (char)(0x80 | ((c >> 6) & 0x3F));
        s += (char)(0x80 | (c & 0x3F));
    } else {
        s += (char)(0xF0 | (c >> 18));
        s += (char)(0x80 | ((c >> 12) & 0x3F));
        s += (char)(0x80 | ((c >> 6) & 0x3F));
        s += (char)(0x80 | (c & 0x3F));
    }
}

}

uint64_t Mix(uint64_t x) {
    x += 0x9e3779b97f4a7c15ull;
    x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ull;
    x = (x ^ (x >> 27)) * 0x94d049bb133111ebull;
    return x ^ (x >> 31);
}

std::vector<uint32_t> CodePoints(const std::string& s, std::vector<int>* starts) {
    std::vector<uint32_t> out;
    for (size_t i = 0; i < s.size();) {
        const unsigned char b = s[i];
        const int length = b < 0x80 ? 1 : (b >> 5) == 6 ? 2 : (b >> 4) == 14 ? 3 : (b >> 3) == 30 ? 4 : 1;
        uint32_t c = length == 1 ? (b < 0x80 ? b : 0xFFFD) : b & (0x7F >> length);
        bool valid = i + length <= s.size();
        for (int k = 1; valid && k < length; k++) {
            const unsigned char next = s[i + k];
            valid = (next & 0xC0) == 0x80;
            c = (c << 6) | (next & 0x3F);
        }
        if (starts) starts->push_back((int)i);
        out.push_back(valid ? c : 0xFFFD);
        i += valid ? length : 1;
    }
    return out;
}

std::string Utf8(uint32_t c) {
    std::string s;
    AppendUtf8(s, c);
    return s;
}

bool Space(uint32_t c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == 0x0B || c == 0x0C || c == 0x85 || c == 0xA0 ||
           c == 0x1680 || Between(c, 0x2000, 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000;
}

bool Spaceless(uint32_t c) {
    return Between(c, 0x0E00, 0x0EFF) || Between(c, 0x1000, 0x109F) || Between(c, 0x1780, 0x17FF) || Between(c, 0x3040, 0x30FF) ||
           Between(c, 0x3400, 0x4DBF) || Between(c, 0x4E00, 0x9FFF) || Between(c, 0xF900, 0xFAFF) || Between(c, 0xFF66, 0xFF9F);
}

Segments Split(const std::string& text, const std::vector<int>& breaks) {
    Segments s;
    s.character.assign(text.size(), -1);
    s.word.assign(text.size(), -1);
    std::vector<int> starts;
    const std::vector<uint32_t> cps = CodePoints(text, &starts);
    int regional = 0;
    bool inWord = false, wordHead = false;
    for (size_t i = 0; i < cps.size(); i++) {
        const uint32_t c = cps[i], previous = i ? cps[i - 1] : 0;
        const bool joins = i > 0 && (Extends(c) || previous == 0x200D || (Virama(previous) && Consonant(c)) || (previous == '\r' && c == '\n') ||
                                     (Regional(c) && regional % 2 == 1));
        regional = Regional(c) ? (joins ? regional + 1 : 1) : 0;
        if (!joins) {
            s.characters++;
            wordHead = !Space(c);
            const bool cut = inWord && wordHead && (Spaceless(c) || Spaceless(previous)) &&
                             std::binary_search(breaks.begin(), breaks.end(), starts[i]);
            if (wordHead && (!inWord || cut)) s.words++;
            inWord = wordHead;
        }
        const int end = i + 1 < cps.size() ? starts[i + 1] : (int)text.size();
        for (int b = starts[i]; b < end; b++) {
            s.character[b] = s.characters - 1;
            s.word[b] = wordHead ? s.words - 1 : -1;
        }
    }
    return s;
}

std::vector<int> Ranks(int count, int direction, uint64_t seed, int* steps) {
    std::vector<int> ranks(std::max(count, 0));
    std::iota(ranks.begin(), ranks.end(), 0);
    *steps = count;
    if (count <= 0) return ranks;
    if (direction == kFromEnd) {
        for (int& r : ranks) r = count - 1 - r;
    } else if (direction == kFromCentre) {
        for (int i = 0; i < count; i++) ranks[i] = (int)std::floor(std::fabs(i - (count - 1) * 0.5));
        *steps = *std::max_element(ranks.begin(), ranks.end()) + 1;
    } else if (direction == kRandom) {
        std::vector<uint64_t> keys(count);
        for (int i = 0; i < count; i++) keys[i] = Mix(seed ^ Mix((uint64_t)i + 1));
        std::vector<int> order(count);
        std::iota(order.begin(), order.end(), 0);
        std::stable_sort(order.begin(), order.end(), [&](int a, int b) { return keys[a] < keys[b]; });
        for (int k = 0; k < count; k++) ranks[order[k]] = k;
    }
    return ranks;
}

std::vector<int> ShuffledRanks(int count, float seed) {
    constexpr uint64_t kMask = (1ull << 48) - 1, kMultiplier = 0x5DEECE66Dull;
    const float scaled = seed * 35432882176.0f;
    const float start = 15234322.0f + scaled;
    const int64_t key = std::isfinite(start) ? (int64_t)std::clamp((double)start, -9.2e18, 9.2e18) : 0;
    uint64_t state = ((uint64_t)key ^ kMultiplier) & kMask;
    const auto next = [&] {
        state = (state * kMultiplier + 0xB) & kMask;
        return (int64_t)(state >> 17);
    };
    std::vector<int> ranks(std::max(count, 0));
    std::iota(ranks.begin(), ranks.end(), 0);
    for (int i = count; i > 1; i--) {
        int64_t j = 0;
        if ((i & -i) == i) {
            j = (i * next()) >> 31;
        } else {
            int64_t bits = 0;
            do {
                bits = next();
                j = bits % i;
            } while (bits - j + (i - 1) > INT32_MAX);
        }
        std::swap(ranks[i - 1], ranks[(size_t)j]);
    }
    return ranks;
}

float Reveal(float progress, int rank, int steps, float softness) {
    if (steps <= 0) return 1;
    const float soft = std::max(softness, 0.0f);
    return std::clamp((progress * (steps + soft) - rank) / (1 + soft), 0.0f, 1.0f);
}

float RangeWeight(int shape, int index, int count, float start, float end) {
    if (count <= 0) return 0;
    if (start > end) std::swap(start, end);
    const float a = (float)index / count, b = (float)(index + 1) / count, x = (a + b) / 2;
    if (shape == kSquare) return std::clamp((std::min(b, end) - std::max(a, start)) * count, 0.0f, 1.0f);
    const float width = end - start;
    if (shape == kRampUp || shape == kRampDown) {
        const float u = width > 1e-6f ? std::clamp((x - start) / width, 0.0f, 1.0f) : (x >= start ? 1.0f : 0.0f);
        return shape == kRampUp ? u : 1 - u;
    }
    if (x < start || x > end || !(width > 1e-6f)) return 0;
    const float u = (x - start) / width;
    if (shape == kTriangle) return 1 - std::fabs(2 * u - 1);
    if (shape == kRound) return std::sqrt(std::max(0.0f, 1 - (2 * u - 1) * (2 * u - 1)));
    return 0.5f - 0.5f * std::cos(6.2831853f * u);
}

std::string CountNumbers(const std::string& text, double add, double multiply, int decimals, int separator) {
    CNumbers();
    const char point = separator == 2 ? ',' : '.';
    const auto group = [&](char c) { return separator == 2 ? c == '.' : c == ',' || (separator == 3 && c == ' '); };
    std::string out;
    for (size_t i = 0; i < text.size();) {
        const bool sign = text[i] == '-' && i + 1 < text.size() && Digit(text[i + 1]) && (i == 0 || (!Word(text[i - 1]) && text[i - 1] != point));
        if (!Digit(text[i]) && !sign) {
            out += text[i++];
            continue;
        }
        size_t j = i + (sign ? 1 : 0), lead = j;
        std::string digits = sign ? "-" : "";
        while (j < text.size() && Digit(text[j])) digits += text[j++];
        while (j - lead <= 3 && j + 3 < text.size() && group(text[j]) && Digit(text[j + 1]) && Digit(text[j + 2]) && Digit(text[j + 3]) &&
               (j + 4 >= text.size() || !Digit(text[j + 4]))) {
            digits += text.substr(j + 1, 3);
            j += 4;
            lead = j - 3;
        }
        int places = 0;
        if (j + 1 < text.size() && text[j] == point && Digit(text[j + 1])) {
            digits += '.';
            j++;
            while (j < text.size() && Digit(text[j])) digits += text[j++], places++;
        }
        const double value = strtod(digits.c_str(), nullptr) * multiply + add;
        out += Format(value, decimals < 0 ? places : std::min(decimals, 6), separator);
        i = j;
    }
    return out;
}

double FrameMs(double ms, int fps) {
    if (!std::isfinite(ms)) return 0;
    const long long rate = std::clamp(fps, 1, 1000), whole = std::llround(std::clamp(ms, -3.6e11, 3.6e11));
    const long long up = (whole + 1) * rate + 999;
    return ((up >= 0 ? up / 1000 : -((999 - up) / 1000)) - 1) * 1000.0 / rate;
}

std::string FormatTimecode(double seconds, double fps, int format) {
    if (!std::isfinite(seconds)) seconds = 0;
    const bool negative = seconds < 0;
    const double s = std::min(std::fabs(seconds), 3.6e8);
    const long long rate = std::isfinite(fps) ? std::llround(std::clamp(fps, 1.0, 1000.0)) : 30;
    const long long frames = (long long)std::floor(s * rate + 1e-6), whole = (long long)std::floor(s + 1e-6);
    const long long hundredths = (long long)std::floor(s * 100 + 1e-6);
    char buffer[64];
    switch (format) {
        case kHMS: snprintf(buffer, sizeof buffer, "%02lld:%02lld:%02lld", whole / 3600, whole / 60 % 60, whole % 60); break;
        case kMS: snprintf(buffer, sizeof buffer, "%02lld:%02lld", whole / 60, whole % 60); break;
        case kMSHundredths:
            snprintf(buffer, sizeof buffer, "%02lld:%02lld.%02lld", hundredths / 6000, hundredths / 100 % 60, hundredths % 100);
            break;
        case kSHundredths: snprintf(buffer, sizeof buffer, "%lld.%02lld", hundredths / 100, hundredths % 100); break;
        case kFrames: snprintf(buffer, sizeof buffer, "%lld", frames); break;
        case kMSF: snprintf(buffer, sizeof buffer, "%02lld:%02lld:%02lld", frames / (60 * rate), frames / rate % 60, frames % rate); break;
        default:
            snprintf(buffer, sizeof buffer, "%02lld:%02lld:%02lld:%02lld", frames / (3600 * rate), frames / (60 * rate) % 60,
                     frames / rate % 60, frames % rate);
    }
    const bool nonzero = format == kFrames || format == kHMSF || format == kMSF ? frames > 0
                         : format == kHMS || format == kMS ? whole > 0 : hundredths > 0;
    return (negative && nonzero ? "-" : "") + std::string(buffer);
}

std::string Scramble(const std::string& text, float progress, int direction, uint64_t seed, int64_t tick, int charset,
                     const std::string& custom, bool keepSpaces, float amount, float start, float end) {
    static const char* const kSets[] = {"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz", "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
                                        "abcdefghijklmnopqrstuvwxyz", "0123456789",
                                        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789", "!#$%&*+-=?@^~<>/|\\{}[]"};
    static const std::vector<uint32_t> kPools[] = {CodePoints(kSets[0]), CodePoints(kSets[1]), CodePoints(kSets[2]),
                                                    CodePoints(kSets[3]), CodePoints(kSets[4]), CodePoints(kSets[5])};
    const std::vector<uint32_t>* pool = &kPools[std::clamp(charset, 0, 5)];
    std::vector<uint32_t> customPool;
    if (charset == kCustom) {
        for (uint32_t c : CodePoints(custom)) if (!Space(c)) customPool.push_back(c);
        if (!customPool.empty()) pool = &customPool;
    }
    const Segments seg = Split(text);
    std::vector<std::pair<int, int>> clusters;
    for (int b = 0; b < (int)text.size(); b++) {
        if (b == 0 || seg.character[b] != seg.character[b - 1]) clusters.push_back({b, b});
        clusters.back().second = b + 1;
    }
    std::vector<int> eligible(clusters.size(), -1);
    int count = 0;
    for (size_t k = 0; k < clusters.size(); k++) {
        const uint32_t c = CodePoints(text.substr(clusters[k].first, clusters[k].second - clusters[k].first))[0];
        if (c != '\n' && c != '\r' && !(keepSpaces && Space(c))) eligible[k] = count++;
    }
    int steps = 0;
    const std::vector<int> ranks = Ranks(count, direction, seed, &steps);
    std::string out;
    out.reserve(text.size());
    for (size_t k = 0; k < clusters.size(); k++) {
        const int e = eligible[k];
        const float selection = (float)(Mix(seed ^ Mix((uint64_t)k + 0xa37ull)) >> 40) / 16777216.0f;
        const float position = ((float)k + 0.5f) / std::max((float)clusters.size(), 1.0f);
        if (e < 0 || Reveal(progress, ranks[e], steps, 0) >= 1 || amount <= selection || position < start || position >= end) {
            out.append(text, clusters[k].first, clusters[k].second - clusters[k].first);
            continue;
        }
        const uint64_t h = Mix(seed ^ Mix((uint64_t)k * 0x632be59bd9b4e019ull + 1) ^ Mix((uint64_t)tick + 0x51ed27ull));
        AppendUtf8(out, (*pool)[h % pool->size()]);
    }
    return out;
}

namespace {

bool Stop(uint32_t c) {
    static const uint32_t stops[] = {'.', ',', '!', '?', ';', ':', 0x2026, 0x3001, 0x3002, 0xFF01, 0xFF0C, 0xFF1A, 0xFF1B, 0xFF1F};
    return std::find(std::begin(stops), std::end(stops), c) != std::end(stops);
}

bool Silent(uint32_t c) {
    return Space(c) || Stop(c) || (c < 128 && !std::isalnum((int)c)) || Between(c, 0x2010, 0x205E) || Between(c, 0x3000, 0x303F) ||
           Between(c, 0xFF01, 0xFF0F);
}

std::vector<uint32_t> Firsts(const std::string& text) {
    std::vector<int> starts;
    const std::vector<uint32_t> cps = CodePoints(text, &starts);
    const Segments s = Split(text);
    std::vector<uint32_t> first(s.characters, 0);
    std::vector<bool> seen(s.characters, false);
    for (size_t i = 0; i < cps.size(); i++) {
        const int c = s.character[starts[i]];
        if (c >= 0 && !seen[c]) seen[c] = true, first[c] = cps[i];
    }
    return first;
}

std::vector<float> Typed(const std::vector<uint32_t>& first, float speed, float pause) {
    std::vector<float> at(first.size());
    const float step = 1 / std::clamp(std::isfinite(speed) ? speed : 30.0f, 0.1f, 1000.0f);
    pause = std::isfinite(pause) ? std::max(pause, 0.0f) : 0;
    float clock = 0;
    for (size_t k = 0; k < first.size(); k++) {
        at[k] = clock;
        if (Space(first[k])) continue;
        clock += step;
        if (Stop(first[k]) && (k + 1 == first.size() || Space(first[k + 1]) || (first[k] >= 0x3000 && !Stop(first[k + 1])))) clock += pause;
    }
    return at;
}

float Signed(uint64_t h) { return (float)(h >> 40) / 8388607.5f - 1; }

}

std::vector<int> SpaceRows(float before, float space, int count, float width) {
    if (count <= 0 || !(space > 0) || !std::isfinite(space) || !std::isfinite(before) || !std::isfinite(width)) return {std::max(count, 0)};
    const auto fit = [&](float room) { return (int)std::clamp(std::floor(room / space + 1e-3f), 0.0f, (float)count); };
    std::vector<int> rows{fit(width - before)};
    if (!(before > 0)) rows[0] = std::max(rows[0], 1);
    const int full = std::max(1, fit(width));
    for (int left = count - rows[0]; left > 0; left -= rows.back()) rows.push_back(std::min(left, full));
    return rows;
}

std::vector<float> TypeTimes(const std::string& text, float speed, float pause) { return Typed(Firsts(text), speed, pause); }

std::vector<float> BlipTimes(const std::string& text, float speed, float pause, int every) {
    const std::vector<uint32_t> first = Firsts(text);
    const std::vector<float> at = Typed(first, speed, pause);
    std::vector<float> out;
    int n = 0;
    for (size_t k = 0; k < first.size(); k++) {
        if (Silent(first[k])) continue;
        if (n++ % std::max(every, 1) == 0) out.push_back(at[k]);
    }
    return out;
}

bool Picked(int index, uint64_t seed, float seconds, float fraction, float every) {
    if (!(fraction < 1)) return true;
    if (!(fraction > 0)) return false;
    const int64_t round = every > 0 && std::isfinite(seconds) ? (int64_t)std::floor((double)seconds / every) : 0;
    return (Signed(Mix(seed ^ 0x5DEECE66Dull ^ Mix((uint64_t)index * 0x9E3779B97F4A7C15ull ^ Mix((uint64_t)round)))) + 1) * 0.5f < fraction;
}

Wiggle Shake(int style, int index, uint64_t seed, float seconds, float speed, float cycles, float spread, float amount, float turn) {
    Wiggle w;
    if (!std::isfinite(seconds)) return w;
    const auto random = [&](int64_t step, uint64_t axis) { return Signed(Mix(seed ^ Mix((uint64_t)index * 0x9E3779B97F4A7C15ull ^ Mix((uint64_t)step ^ axis << 56)))); };
    if (style <= 1) {
        const double clock = (double)seconds * std::max(speed, 0.0f);
        const int64_t step = (int64_t)std::floor(clock);
        const float f = style == 0 ? (float)(clock - (double)step) : 0, s = f * f * (3 - 2 * f);
        const auto at = [&](uint64_t axis) {
            const float from = random(step, axis), to = random(step + 1, axis);
            return from + (to - from) * s;
        };
        w.x = amount * at(1);
        w.y = amount * at(2);
        w.angle = turn * at(3);
        return w;
    }
    const float phase = 6.2831853f * (float)std::fmod((double)seconds * cycles, 1.0) - index * spread * 0.017453293f;
    if (style == 2) w.y = amount * std::sin(phase);
    else if (style == 3) w.x = amount * std::cos(phase), w.y = amount * std::sin(phase);
    else w.angle = turn * std::sin(phase);
    return w;
}

}

