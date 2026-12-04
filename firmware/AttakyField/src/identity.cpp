#include "identity.h"

#include <ctype.h>
#include <string.h>

namespace identity {
namespace {

struct Company {
    uint16_t id;
    const char* vendor;
    const char* kind;  // "" when the maker ships every kind of device
};

// SIG company identifiers, the same ones the app carries. Each vendor that
// ships exactly one kind of BLE device names that kind here; the platforms
// (Apple, Google, Microsoft, Samsung, Sony, Huawei) intentionally do not,
// because one identifier covers phones, watches, buds and computers alike.
const Company kCompanies[] = {
    {0x0001, "nokia", ""},
    {0x0006, "microsoft", ""},
    {0x0008, "motorola", ""},
    {0x004C, "apple", ""},
    {0x0055, "plantronics", "audio"},
    {0x0057, "harman", "audio"},
    {0x006B, "polar", "wearable"},
    {0x0075, "samsung", ""},
    {0x0087, "garmin", "wearable"},
    {0x0089, "gn", "audio"},
    {0x008C, "gimbal", "beacon"},
    {0x009E, "bose", "audio"},
    {0x009F, "suunto", "wearable"},
    {0x00CC, "beats", "audio"},
    {0x00D0, "dexcom", "health"},
    {0x00E0, "google", ""},
    {0x011F, "volkswagen", "vehicle"},
    {0x012D, "sony", ""},
    {0x0157, "huami", "wearable"},
    {0x0171, "amazon", ""},
    {0x017C, "mercedes", "vehicle"},
    {0x01DA, "logitech", ""},
    {0x022B, "tesla", "vehicle"},
    {0x027D, "huawei", ""},
    {0x02B2, "oura", "wearable"},
    {0x038F, "xiaomi", ""},
    {0x03BB, "abbott", "health"},
    {0x03FF, "withings", "wearable"},
    {0x0494, "sennheiser", "audio"},
    {0x0553, "nintendo", "input"},
    {0x05A7, "sonos", "audio"},
    {0x05EB, "bmw", "vehicle"},
    {0x067C, "tile", "tracker"},
    {0x0723, "ford", "vehicle"},
    {0x072F, "oneplus", ""},
    {0x079A, "oppo", ""},
    {0x07C9, "skullcandy", "audio"},
    {0x0826, "hyundai", "vehicle"},
    {0x0837, "vivo", ""},
    {0x08A4, "realme", ""},
    {0x08C3, "chipolo", "tracker"},
    {0x0977, "toyota", "vehicle"},
    {0x0CC2, "anker", ""},
    {0x0CC3, "hmd", ""},
};

struct Oui {
    uint8_t prefix[3];
    const char* vendor;
};

// Only blocks that have been checked against the registry. An OUI hit names
// the maker and nothing more; the name and services supply the kind.
const Oui kOuis[] = {
    {{0x00, 0x1C, 0xB3}, "apple"},
    {{0x3C, 0x07, 0x54}, "apple"},
    {{0x00, 0x03, 0x93}, "apple"},
    {{0xF0, 0x18, 0x98}, "apple"},
    {{0xC8, 0x7B, 0x23}, "bose"},
};

struct Word {
    const char* needle;
    const char* kind;
};

// The app's name rules, in the app's order: a specific word beats a general
// one, so "airpods case" is audio before "case" could mean anything else.
const Word kWords[] = {
    {"airpods", "audio"}, {"buds", "audio"}, {"earbud", "audio"}, {"headphone", "audio"},
    {"headset", "audio"}, {"speaker", "audio"}, {"soundbar", "audio"}, {"boombox", "audio"},
    {"jabra", "audio"}, {"bose", "audio"}, {"beats", "audio"}, {"sonos", "audio"},
    {"jbl", "audio"}, {"sennheiser", "audio"}, {"soundcore", "audio"}, {"tws", "audio"},
    {"wh-", "audio"}, {"wf-", "audio"}, {"sony", "audio"},

    {"watch", "wearable"}, {"fitbit", "wearable"}, {"garmin", "wearable"}, {"whoop", "wearable"},
    {"band", "wearable"}, {"ring", "wearable"}, {"amazfit", "wearable"}, {"oura", "wearable"},

    {"airtag", "tracker"}, {"smarttag", "tracker"}, {"tile", "tracker"}, {"chipolo", "tracker"},
    {"tracker", "tracker"}, {"trackr", "tracker"}, {"itag", "tracker"},

    {"beacon", "beacon"}, {"ibeacon", "beacon"}, {"eddystone", "beacon"}, {"estimote", "beacon"},
    {"altbeacon", "beacon"},

    {"keyboard", "input"}, {"keychron", "input"}, {"mouse", "input"}, {"trackpad", "input"},
    {"gamepad", "input"}, {"controller", "input"}, {"dualsense", "input"}, {"dualshock", "input"},
    {"xbox", "input"}, {"joy-con", "input"}, {"logitech", "input"}, {"kbd", "input"},

    {"square", "payment"}, {"sumup", "payment"}, {"zettl", "payment"}, {"card reader", "payment"},
    {"terminal", "payment"},

    {"printer", "printer"}, {"brother", "printer"}, {"epson", "printer"}, {"canon", "printer"},
    {"xerox", "printer"},

    {"thermo", "health"}, {"glucose", "health"}, {"oximeter", "health"}, {"pulse", "health"},
    {"blood", "health"}, {"scale", "health"}, {"medical", "health"}, {"dexcom", "health"},
    {"omnipod", "health"},

    {"tesla", "vehicle"}, {"obd", "vehicle"}, {"carplay", "vehicle"}, {"android auto", "vehicle"},
    {"vehicle", "vehicle"}, {"scooter", "vehicle"}, {"bmw", "vehicle"}, {"mercedes", "vehicle"},
    {"toyota", "vehicle"}, {"honda", "vehicle"}, {"ford", "vehicle"}, {"chevrolet", "vehicle"},
    {"nissan", "vehicle"}, {"volvo", "vehicle"}, {"porsche", "vehicle"}, {"volkswagen", "vehicle"},
    {"subaru", "vehicle"}, {"mazda", "vehicle"}, {"jeep", "vehicle"}, {"lexus", "vehicle"},
    {"hyundai", "vehicle"}, {"renault", "vehicle"}, {"peugeot", "vehicle"}, {"jaguar", "vehicle"},
    {"land rover", "vehicle"}, {"skoda", "vehicle"}, {"opel", "vehicle"}, {"citroen", "vehicle"},

    {"router", "network"}, {"gateway", "network"}, {"access point", "network"},
    {"mesh", "network"}, {"extender", "network"}, {"wifi", "network"},

    {"tv", "media"}, {"roku", "media"}, {"chromecast", "media"}, {"fire tv", "media"},
    {"firetv", "media"}, {"shield", "media"}, {"projector", "media"},

    {"macbook", "computer"}, {"laptop", "computer"}, {"thinkpad", "computer"},
    {"surface", "computer"}, {"desktop", "computer"}, {"imac", "computer"},

    {"iphone", "phone"}, {"pixel", "phone"}, {"galaxy", "phone"}, {"sm-g", "phone"},
    {"sm-a", "phone"}, {"sm-s", "phone"}, {"redmi", "phone"}, {"oneplus", "phone"},
    {"moto ", "phone"}, {"phone", "phone"}, {"xiaomi", "phone"}, {"huawei", "phone"},
    {"honor", "phone"}, {"oppo", "phone"}, {"vivo", "phone"}, {"realme", "phone"},
};

/** Case-insensitive substring test; the name arrives in whatever case the vendor chose. */
bool containsInsensitive(const char* haystack, const char* needle) {
    const size_t n = strlen(needle);
    if (n == 0) return false;
    for (const char* p = haystack; *p; p++) {
        size_t i = 0;
        while (i < n && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i]))
            i++;
        if (i == n) return true;
    }
    return false;
}

const char* kindFromName(const char* name) {
    if (name == nullptr || name[0] == '\0') return "";
    for (const Word& w : kWords) {
        if (containsInsensitive(name, w.needle)) return w.kind;
    }
    return "";
}

const Company* companyById(uint16_t id) {
    for (const Company& c : kCompanies) {
        if (c.id == id) return &c;
    }
    return nullptr;
}

// Service UUIDs that settle a kind on their own. Services every device
// carries (battery, device information, generic access) are deliberately
// absent: "has a battery" is not a category.
const char* kindFromService(uint16_t id) {
    switch (id) {
        case 0x1802: return "tracker";   // Immediate Alert (find-me)
        case 0x1808: return "health";    // Glucose
        case 0x1809: return "health";    // Health Thermometer
        case 0x180D: return "wearable";  // Heart Rate
        case 0x1810: return "health";    // Blood Pressure
        case 0x1811: return "phone";     // Alert Notification
        case 0x1812: return "input";     // Human Interface Device
        case 0x1814: return "wearable";  // Running Speed and Cadence
        case 0x1816: return "wearable";  // Cycling Speed and Cadence
        case 0x1826: return "wearable";  // Fitness Machine
        case 0x1827: return "network";   // Mesh Provisioning
        case 0x184E: return "audio";     // Audio Stream Control (LE Audio)
        case 0x1851: return "audio";     // Basic Audio Announcement
        case 0x1852: return "audio";     // Broadcast Audio Announcement
        case 0xFD6F: return "phone";     // Exposure Notification
        case 0xFEAA: return "beacon";    // Eddystone
        default: return "";
    }
}

const char* vendorFromService(uint16_t id) {
    // Fast Pair: earbuds and trackers both use it, so only the maker is known.
    return id == 0xFE2C ? "google" : "";
}

const Oui* ouiOf(const uint8_t mac[6]) {
    for (const Oui& o : kOuis) {
        if (o.prefix[0] == mac[0] && o.prefix[1] == mac[1] && o.prefix[2] == mac[2]) return &o;
    }
    return nullptr;
}

}  // namespace

Id resolve(const char* name, uint16_t company, const uint16_t* uuids, int uuidCount,
           const uint8_t mac[6], uint8_t addrType) {
    const Company* c = companyById(company);

    // Kind: name, then a service, then the company's own speciality, then the
    // address prefix. Specificity order, not confidence order: a device calls
    // itself a headset, a service list says HID, a company id says nothing.
    const char* kind = kindFromName(name);
    if (kind[0] == '\0') {
        for (int i = 0; i < uuidCount; i++) {
            const char* k = kindFromService(uuids[i]);
            if (k[0] != '\0') {
                kind = k;
                break;
            }
        }
    }
    if (kind[0] == '\0' && c != nullptr) kind = c->kind;

    const Oui* oui = (addrType == 0) ? ouiOf(mac) : nullptr;
    if (kind[0] == '\0' && oui != nullptr && strcmp(oui->vendor, "bose") == 0) kind = "audio";

    // Vendor: the company identifier is signed by the maker; a service name is
    // a hint; a public address prefix is the last resort.
    const char* vendor = c != nullptr ? c->vendor : "";
    if (vendor[0] == '\0') {
        for (int i = 0; i < uuidCount; i++) {
            const char* v = vendorFromService(uuids[i]);
            if (v[0] != '\0') {
                vendor = v;
                break;
            }
        }
    }
    if (vendor[0] == '\0' && oui != nullptr) vendor = oui->vendor;

    return Id{vendor, kind};
}

}  // namespace identity
