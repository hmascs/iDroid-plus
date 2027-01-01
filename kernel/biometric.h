// SPDX-License-Identifier: GPL-3.0-or-later

// The software model behind /dev/annibale-fp, the ioctl ABI the Mesa Touch ID plugin
// (guest/touchid/libBKDM1.dylib, ported from hackios-redmi-k90-annibale, MIT) uses to ask
// for an enrollment, a match and the identity list. The driver in K90 owns a QFS4008
// sensor and a QTEE trustlet; here the "sensor" is Android's BiometricPrompt (through the
// app's biometric.sock) and the templates live in the software SEP's sbio endpoint.
//
// This header is pure logic so tests/host/biometrictest.cpp can exercise it on the host;
// kernel/bsd.cpp holds the fd, ioctl copy-in/out and host-socket side.
#pragma once

#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace idroid::biometric {

inline constexpr const char* kDevice = "/dev/annibale-fp";
inline constexpr uint32_t kAbiVersion = 1;
inline constexpr uint32_t kMaxIdentities = 5;
inline constexpr uint32_t kMaxAcmCtx = 64;
// One Android BiometricPrompt confirmation per enrollment step. Real Mesa firmware asks
// for 16 partial touches; with a whole-finger system prompt three confirmations give the
// Settings enrollment UI real progress (3/3) without looking like a stuck screen.
inline constexpr uint32_t kEnrollSteps = 3;
// The panel geometry announced in Status is only informational (the FOD HUD coordinates
// are not used on iDroid); they match the iPhone 14 Pro default ikernel panel.
inline constexpr uint32_t kPanelW = 1170, kPanelH = 2532;
inline constexpr uint32_t kFodX = 585, kFodY = 1266;

// ABI, identical to the ported helper's annibale_fp.h structures.
enum Op : uint32_t { kOpIdle = 0, kOpEnroll = 1, kOpMatch = 2, kOpDetect = 3 };

struct IdentityRec {
  uint32_t slot_id;
  uint32_t uid;
  uint8_t uuid[16];
  char name[64];
};

struct Status {
  uint32_t version;
  uint32_t powered;
  uint32_t fw_open;
  uint32_t km_ready;
  uint32_t gk_ready;
  uint32_t panel_on;
  uint32_t fod_down;
  uint32_t fod_px;
  uint32_t fod_py;
  uint32_t gpio164_cfg;
  uint32_t gpio164_io;
  uint32_t gpio85_cfg;
  uint32_t gpio85_io;
  uint32_t identity_count;
  uint32_t active_op;
  int32_t last_ta_status;
  int32_t last_errno;
  uint32_t reserved;
  uint64_t chip_id;
  uint64_t gk_sid;
  uint64_t authenticator_id;
};

struct ProbeRes {
  uint64_t fpapp_chip_id;
  uint64_t authenticator_id;
  uint32_t fpapp_ok;
  int32_t open_fw_status;
  int32_t bge_status;
  int32_t enc_key_status;
  int32_t storage_status;
  int32_t retrieve_status;
  uint32_t ta_finger_count;
  uint32_t synced_identities;
};

struct TokenTest {
  uint64_t challenge;
  uint64_t gk_sid;
  int32_t hmac_share_status;
  int32_t enc_key_status;
  int32_t gk_status;
  int32_t gen_challenge_status;
  int32_t verify_auth_status;
  int32_t revoke_status;
};

struct List {
  uint32_t count;
  uint32_t reserved;
  IdentityRec items[kMaxIdentities];
};

struct EnrollBegin {
  uint32_t uid;
  uint8_t uuid[16];
  char name[64];
  uint32_t slot_id_out;
  int32_t ta_status;
};

struct EnrollStep {
  uint32_t timeout_ms;
  uint32_t wait_finger;
  int32_t ta_status;
  int32_t capture_code;
  uint32_t steps_remaining;
  uint32_t total_steps;
  uint32_t done;
  uint32_t committed;
};

struct MatchReq {
  uint32_t uid;
  uint32_t timeout_ms;
  uint32_t wait_finger;
  uint32_t for_unlock;
  uint32_t for_credential_set;
  uint32_t acm_context_len;
  uint8_t acm_context[kMaxAcmCtx];
  int32_t ta_status;
  int32_t match_status;
  uint32_t bio_unlock_armed;
  uint32_t acm_granted;
  IdentityRec matched;
};

struct DeleteReq {
  uint32_t mode;
  uint32_t slot_id;
  uint32_t uid;
  uint8_t uuid[16];
  int32_t ta_status;
};

enum DeleteMode : uint32_t {
  kDeleteByUuid = 0,
  kDeleteBySlot = 1,
  kDeleteAllUid = 2,
  kDeleteAll = 3,
};

// Darwin's <sys/ioccom.h> encoding: IOC_OUT 0x40000000, IOC_IN 0x80000000, length in bits
// 16..29, group in 8..15, number in 0..7. The plugin's ioctl numbers come from that header.
constexpr uint32_t ioc(uint32_t inout, uint32_t group, uint32_t num, uint32_t len) {
  return inout | ((len & 0x1fffu) << 16) | (group << 8) | num;
}
constexpr uint32_t kIocGetStatus = ioc(0x40000000u, 'F', 1, sizeof(Status));
constexpr uint32_t kIocProbe = ioc(0x40000000u, 'F', 2, sizeof(ProbeRes));
constexpr uint32_t kIocTokenTest = ioc(0x40000000u, 'F', 3, sizeof(TokenTest));
constexpr uint32_t kIocList = ioc(0x40000000u, 'F', 4, sizeof(List));
constexpr uint32_t kIocEnrollBegin = ioc(0xc0000000u, 'F', 5, sizeof(EnrollBegin));
constexpr uint32_t kIocEnrollStep = ioc(0xc0000000u, 'F', 6, sizeof(EnrollStep));
constexpr uint32_t kIocMatch = ioc(0xc0000000u, 'F', 7, sizeof(MatchReq));
constexpr uint32_t kIocCancel = ioc(0x20000000u, 'F', 8, 0);
constexpr uint32_t kIocDelete = ioc(0xc0000000u, 'F', 9, sizeof(DeleteReq));
constexpr uint32_t kIocDisplayState = ioc(0x80000000u, 'F', 10, sizeof(uint32_t));
constexpr uint32_t kIocDropUnlock = ioc(0x20000000u, 'F', 11, 0);
constexpr uint32_t kIocWaitFinger = ioc(0xc0000000u, 'F', 12, sizeof(uint32_t));

static_assert(sizeof(Status) == 96);
static_assert(sizeof(ProbeRes) == 48);
static_assert(sizeof(TokenTest) == 40);
static_assert(sizeof(List) == 448);
static_assert(sizeof(EnrollBegin) == 92);
static_assert(sizeof(EnrollStep) == 32);
static_assert(sizeof(MatchReq) == 192);
static_assert(sizeof(DeleteReq) == 32);
static_assert(kIocGetStatus == 0x40604601u);
static_assert(kIocEnrollBegin == 0xc05c4605u);
static_assert(kIocMatch == 0xc0c04607u);
static_assert(kIocWaitFinger == 0xc004460cu);

// The identity catalog persisted in the guest data volume next to sep-state.bin:
// magic "IDBIO001" (8) + version (4) + count (4) + reserved (4) + 5 records (440) + CRC32 (4).
inline constexpr size_t kCatalogSize = 8 + 4 + 4 + 4 + kMaxIdentities * sizeof(IdentityRec) + 4;  // 464
inline constexpr uint32_t kCatalogVersion = 1;

inline uint32_t crc32(const uint8_t* data, size_t len) {
  uint32_t crc = 0xffffffffu;
  for (size_t i = 0; i < len; ++i) {
    crc ^= data[i];
    for (int b = 0; b < 8; ++b) crc = (crc >> 1) ^ (0xedb88320u & (0u - (crc & 1u)));
  }
  return ~crc;
}

inline bool uuid_zero(const uint8_t uuid[16]) {
  for (int i = 0; i < 16; ++i)
    if (uuid[i]) return false;
  return true;
}

struct EnrollStepResult {
  int32_t err = 0;
  uint32_t capture_code = 0;
  uint32_t steps_remaining = 0;
  uint32_t total_steps = kEnrollSteps;
  uint32_t done = 0;
  uint32_t committed = 0;
};

struct MatchResult {
  int32_t status = 0;  // 1 match, -1 no match, 0 canceled/timeout
  IdentityRec matched{};
  bool matched_valid = false;
};

class Model {
 public:
  uint32_t count() const { return count_; }
  const IdentityRec* items() const { return items_; }
  const IdentityRec* find_uuid(const uint8_t uuid[16]) const {
    for (uint32_t i = 0; i < count_; ++i)
      if (!memcmp(items_[i].uuid, uuid, 16)) return &items_[i];
    return nullptr;
  }
  bool pending() const { return pending_; }
  const IdentityRec* pending_rec() const { return pending_ ? &pending_rec_ : nullptr; }
  uint32_t pending_steps_done() const { return steps_done_; }
  uint32_t active_op() const { return active_op_; }
  bool display_on() const { return display_on_; }

  void set_active_op(uint32_t op) { active_op_ = op; }
  void set_display_on(bool on) {
    display_on_ = on;
    if (!on) {
      pending_ = false;
      steps_done_ = 0;
      if (active_op_ == kOpEnroll) active_op_ = kOpIdle;
    }
  }

  void cancel() {
    pending_ = false;
    steps_done_ = 0;
    if (active_op_ == kOpEnroll || active_op_ == kOpMatch) active_op_ = kOpIdle;
  }

  int32_t enroll_begin(uint32_t uid, const uint8_t uuid[16], const char* name,
                       uint32_t* slot_out) {
    uint32_t slot = 0;
    for (uint32_t s = 1; s <= kMaxIdentities; ++s) {
      if (slot_used(s)) continue;
      slot = s;
      break;
    }
    if (!slot) return ENOSPC;
    if (!uuid || uuid_zero(uuid)) return EINVAL;
    if (find_uuid(uuid) != nullptr) return EEXIST;
    memset(&pending_, 0, sizeof pending_);
    pending_ = true;
    pending_rec_.slot_id = slot;
    pending_rec_.uid = uid;
    memcpy(pending_rec_.uuid, uuid, 16);
    if (name) {
      size_t n = 0;
      while (n + 1 < sizeof(pending_rec_.name) && name[n]) ++n;
      memcpy(pending_rec_.name, name, n);
      pending_rec_.name[n] = 0;
    }
    steps_done_ = 0;
    active_op_ = kOpEnroll;
    if (slot_out) *slot_out = slot;
    return 0;
  }

  // auth_ok is the answer of one Android BiometricPrompt confirmation.
  EnrollStepResult enroll_step(bool auth_ok) {
    EnrollStepResult r;
    r.total_steps = kEnrollSteps;
    if (!pending_) {
      r.err = EINVAL;
      return r;
    }
    if (!auth_ok) {
      pending_ = false;
      steps_done_ = 0;
      active_op_ = kOpIdle;
      r.err = EIO;
      return r;
    }
    ++steps_done_;
    if (steps_done_ < kEnrollSteps) {
      r.capture_code = 1;
      r.steps_remaining = kEnrollSteps - steps_done_;
      return r;
    }
    if (count_ >= kMaxIdentities) {
      pending_ = false;
      steps_done_ = 0;
      active_op_ = kOpIdle;
      r.err = ENOSPC;
      return r;
    }
    items_[count_++] = pending_rec_;
    pending_ = false;
    steps_done_ = 0;
    active_op_ = kOpIdle;
    r.capture_code = 2;
    r.steps_remaining = 0;
    r.done = 1;
    r.committed = 1;
    return r;
  }

  // Resolves a completed Android authentication against the catalog. The caller is
  // responsible for the SEP sbio verification itself (kernel glue does that before
  // trusting the result).
  MatchResult match(bool auth_ok, uint32_t uid, uint32_t* out_index = nullptr) const {
    MatchResult r;
    if (!auth_ok) {
      r.status = 0;
      return r;
    }
    for (uint32_t i = 0; i < count_; ++i) {
      if (uid == 0xffffffffu || uid == 0 || items_[i].uid == uid) {
        r.status = 1;
        r.matched = items_[i];
        r.matched_valid = true;
        if (out_index) *out_index = i;
        break;
      }
    }
    if (r.status == 0) r.status = -1;
    return r;
  }

  // Removes identities; returns ENOENT when nothing matched. removed_uuids/removed_n are
  // filled with at most 5 UUIDs so the caller can delete the SEP templates too.
  int32_t erase(uint32_t mode, uint32_t slot_id, uint32_t uid, const uint8_t uuid[16],
                uint8_t removed_uuids[][16], uint32_t* removed_n) {
    uint32_t removed = 0;
    bool found = false;
    uint32_t keep = 0;
    for (uint32_t i = 0; i < count_; ++i) {
      bool hit = false;
      switch (mode) {
        case kDeleteByUuid: hit = uuid && !memcmp(items_[i].uuid, uuid, 16); break;
        case kDeleteBySlot: hit = items_[i].slot_id == slot_id; break;
        case kDeleteAllUid: hit = uid == 0xffffffffu || items_[i].uid == uid; break;
        case kDeleteAll: hit = true; break;
        default: return EINVAL;
      }
      if (hit) {
        found = true;
        if (removed_uuids && removed < kMaxIdentities) memcpy(removed_uuids[removed], items_[i].uuid, 16);
        ++removed;
      } else {
        if (keep != i) items_[keep] = items_[i];
        ++keep;
      }
    }
    if (pending_) {
      bool hit_pending = false;
      switch (mode) {
        case kDeleteByUuid: hit_pending = uuid && !memcmp(pending_rec_.uuid, uuid, 16); break;
        case kDeleteBySlot: hit_pending = pending_rec_.slot_id == slot_id; break;
        case kDeleteAllUid: hit_pending = uid == 0xffffffffu || pending_rec_.uid == uid; break;
        case kDeleteAll: hit_pending = true; break;
        default: break;
      }
      if (hit_pending) {
        found = true;
        pending_ = false;
        steps_done_ = 0;
      }
    }
    memset(items_ + keep, 0, (count_ - keep) * sizeof(IdentityRec));
    count_ = keep;
    if (!found) return ENOENT;
    if (removed_n) *removed_n = removed;
    return 0;
  }

  // The SEP sbio endpoint is the source of truth for template existence, but it does
  // not expose the ids of enrolled templates. When its count differs from the catalog
  // (for example after deleting the passcode cleared the SEP), every identity is
  // dropped so the user re-enrolls against an empty SEP instead of matching a ghost.
  bool reconcile(uint32_t sep_enrolled) {
    if (sep_enrolled == count_) return false;
    memset(items_, 0, sizeof items_);
    count_ = 0;
    pending_ = false;
    steps_done_ = 0;
    return true;
  }

  bool restore(const uint8_t* in, size_t len) {
    if (!in || len != kCatalogSize) return false;
    if (memcmp(in, "IDBIO001", 8) != 0) return false;
    uint32_t version = 0, count = 0, reserved = 0, crc = 0;
    memcpy(&version, in + 8, 4);
    memcpy(&count, in + 12, 4);
    memcpy(&reserved, in + 16, 4);
    memcpy(&crc, in + kCatalogSize - 4, 4);
    if (version != kCatalogVersion || reserved != 0 || count > kMaxIdentities) return false;
    if (crc32(in, kCatalogSize - 4) != crc) return false;
    IdentityRec tmp[kMaxIdentities];
    memset(tmp, 0, sizeof tmp);
    memcpy(tmp, in + 20, count * sizeof(IdentityRec));
    bool slots[kMaxIdentities + 1] = {};
    for (uint32_t i = 0; i < count; ++i) {
      if (tmp[i].slot_id < 1 || tmp[i].slot_id > kMaxIdentities) return false;
      if (slots[tmp[i].slot_id]) return false;
      if (uuid_zero(tmp[i].uuid)) return false;
      for (uint32_t j = 0; j < i; ++j)
        if (!memcmp(tmp[i].uuid, tmp[j].uuid, 16)) return false;
      if (!memchr(tmp[i].name, 0, sizeof tmp[i].name)) return false;
      slots[tmp[i].slot_id] = true;
    }
    memcpy(items_, tmp, sizeof tmp);
    count_ = count;
    pending_ = false;
    steps_done_ = 0;
    return true;
  }

  void persist(uint8_t out[kCatalogSize]) const {
    memset(out, 0, kCatalogSize);
    memcpy(out, "IDBIO001", 8);
    uint32_t version = kCatalogVersion, count = count_, reserved = 0;
    memcpy(out + 8, &version, 4);
    memcpy(out + 12, &count, 4);
    memcpy(out + 16, &reserved, 4);
    memcpy(out + 20, items_, count * sizeof(IdentityRec));
    uint32_t crc = crc32(out, kCatalogSize - 4);
    memcpy(out + kCatalogSize - 4, &crc, 4);
  }

 private:
  bool slot_used(uint32_t slot) const {
    if (pending_ && pending_rec_.slot_id == slot) return true;
    for (uint32_t i = 0; i < count_; ++i)
      if (items_[i].slot_id == slot) return true;
    return false;
  }

  uint32_t count_ = 0;
  IdentityRec items_[kMaxIdentities] = {};
  bool pending_ = false;
  IdentityRec pending_rec_{};
  uint32_t steps_done_ = 0;
  uint32_t active_op_ = kOpIdle;
  bool display_on_ = true;
};

}  // namespace idroid::biometric
