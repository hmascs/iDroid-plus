// SPDX-License-Identifier: GPL-3.0-or-later

// 主机测试：/dev/annibale-fp 的软件模型（kernel/biometric.h）与软件 keybag 的
// BioUnlocked（sls=7 / ss|=0x10）状态机（kernel/sep.h）。
//   scripts/test-host.sh
#include <cstdio>
#include <cstring>

#include "../../kernel/biometric.h"
#include "../../kernel/sep.h"

static int failures;

static void check(bool ok, const char* what) {
  printf("%s %s\n", ok ? "ok" : "FAIL", what);
  if (!ok) ++failures;
}

using namespace idroid::biometric;

static void fill_uuid(uint8_t uuid[16], uint8_t seed) {
  for (int i = 0; i < 16; ++i) uuid[i] = static_cast<uint8_t>(seed + i);
}

static void test_model() {
  Model m;
  check(m.count() == 0, "空目录初始没有指纹");

  uint8_t uuid1[16], uuid2[16], uuid_zero[16] = {};
  fill_uuid(uuid1, 1);
  fill_uuid(uuid2, 0x40);

  check(m.enroll_begin(501, uuid_zero, "Zero", nullptr) == EINVAL && !m.pending(),
        "全零 UUID 的注册被拒绝");

  uint32_t slot = 0;
  check(m.enroll_begin(501, uuid1, "拇指", &slot) == 0 && slot == 1 && m.pending(),
        "注册开始：分配 slot 1 并进入待定状态");

  EnrollStepResult r = m.enroll_step(true);
  check(r.err == 0 && r.capture_code == 1 && r.steps_remaining == kEnrollSteps - 1 && !r.done,
        "第 1 步成功：尚未提交");
  r = m.enroll_step(true);
  check(r.err == 0 && r.steps_remaining == 1 && !r.done && m.pending(),
        "第 2 步成功：还差一步");
  r = m.enroll_step(true);
  check(r.err == 0 && r.done == 1 && r.committed == 1 && r.capture_code == 2 && r.steps_remaining == 0,
        "第 3 步成功：提交注册");
  check(m.count() == 1 && m.items()[0].slot_id == 1 && m.items()[0].uid == 501 &&
            !memcmp(m.items()[0].uuid, uuid1, 16) && !strcmp(m.items()[0].name, "拇指"),
        "提交后的目录记录与输入一致");
  check(!m.pending(), "提交后清除待定状态");
  check(m.enroll_begin(501, uuid1, "dup", &slot) == EEXIST, "已提交 UUID 的重复注册被拒绝");

  // 注册失败（Android 提示被取消）：不提交、不占 slot。
  slot = 0;
  check(m.enroll_begin(501, uuid2, "食指", &slot) == 0 && slot == 2, "第二个指纹从 slot 2 开始");
  r = m.enroll_step(false);
  check(r.err == EIO && !m.pending() && m.count() == 1 && m.active_op() == kOpIdle,
        "取消认证使注册失败且不改变目录");

  // 满额：5 枚之后第 6 枚返回 ENOSPC。
  Model full;
  for (uint8_t i = 0; i < kMaxIdentities; ++i) {
    uint8_t u[16];
    fill_uuid(u, static_cast<uint8_t>(i + 1));
    uint32_t s = 0;
    check(full.enroll_begin(501, u, "f", &s) == 0 && s == i + 1, "顺序分配 slot 1..5");
    for (uint32_t k = 0; k < kEnrollSteps; ++k) full.enroll_step(true);
  }
  uint8_t extra[16];
  fill_uuid(extra, 0x70);
  check(full.enroll_begin(501, extra, "f", &slot) == ENOSPC && full.count() == kMaxIdentities,
        "第 6 枚指纹返回 ENOSPC");

  // 匹配：失败返回 0，成功按 uid 过滤，找不到用户返回 -1。
  MatchResult mr = m.match(false, 501);
  check(mr.status == 0 && !mr.matched_valid, "未通过认证的匹配请求没有结果");
  mr = m.match(true, 501);
  check(mr.status == 1 && mr.matched.uid == 501 && !memcmp(mr.matched.uuid, uuid1, 16),
        "认证通过后按 uid 返回匹配记录");
  mr = m.match(true, 0xffffffffu);
  check(mr.status == 1 && mr.matched.slot_id == 1, "uid=0xffffffff 匹配任意用户");
  mr = m.match(true, 999);
  check(mr.status == -1 && !mr.matched_valid, "不存在的用户没有匹配");
  check(m.match(true, 501).matched_valid, "匹配不修改目录");

  // 删除：按 UUID、按 slot、按 uid、全部；不存在的删除返回 ENOENT。
  uint8_t removed[kMaxIdentities][16] = {};
  uint32_t removed_n = 0;
  check(m.erase(kDeleteByUuid, 0, 501, uuid2, nullptr, nullptr) == ENOENT,
        "删除不存在的 UUID 返回 ENOENT");
  check(m.erase(kDeleteByUuid, 0, 501, uuid1, removed, &removed_n) == 0 && removed_n == 1 &&
            m.count() == 0 && !memcmp(removed[0], uuid1, 16),
        "按 UUID 删除并返回被删模板 id");
  check(full.erase(kDeleteBySlot, 3, 0, nullptr, removed, &removed_n) == 0 && full.count() == 4,
        "按 slot 删除");
  check(full.items()[0].slot_id == 1 && full.items()[2].slot_id == 4, "删除后目录保持顺序");
  uint32_t reused = 0;
  uint8_t u9[16];
  fill_uuid(u9, 0x20);
  check(full.enroll_begin(501, u9, "f", &reused) == 0 && reused == 3,
        "被删除的 slot 3 可被新指纹复用");
  check(full.erase(kDeleteAllUid, 0, 501, nullptr, nullptr, nullptr) == 0 && full.count() == 0,
        "按 uid 清空全部指纹");

  // 持久化：往返一致，坏魔数/坏 CRC/重复 slot/未终止名字被拒。
  uint8_t blob[kCatalogSize];
  m.enroll_begin(501, uuid1, "a", &slot);
  for (uint32_t i = 0; i < kEnrollSteps; ++i) m.enroll_step(true);
  m.enroll_begin(501, uuid2, "b", &slot);
  for (uint32_t i = 0; i < kEnrollSteps; ++i) m.enroll_step(true);
  m.persist(blob);
  check(sizeof blob == 464, "目录记录固定 464 字节");
  Model restored;
  check(restored.restore(blob, sizeof blob) && restored.count() == 2 &&
            !memcmp(restored.items()[1].uuid, uuid2, 16) && !strcmp(restored.items()[1].name, "b"),
        "持久化往返：恢复两枚指纹");
  uint8_t bad[kCatalogSize];
  memcpy(bad, blob, sizeof bad);
  bad[0] = 'X';
  Model rejected;
  check(!rejected.restore(bad, sizeof bad) && rejected.count() == 0, "坏魔数记录被拒");
  memcpy(bad, blob, sizeof bad);
  bad[kCatalogSize - 1] ^= 0xff;
  check(!rejected.restore(bad, sizeof bad), "坏 CRC 记录被拒");
  memcpy(bad, blob, sizeof bad);
  uint32_t version = 2;
  memcpy(bad + 8, &version, 4);
  uint32_t crc = crc32(bad, kCatalogSize - 4);
  memcpy(bad + kCatalogSize - 4, &crc, 4);
  check(!rejected.restore(bad, sizeof bad), "未知版本记录被拒");
  memcpy(bad, blob, sizeof bad);
  IdentityRec recs[kMaxIdentities];
  memcpy(recs, blob + 20, 2 * sizeof(IdentityRec));
  recs[1].slot_id = recs[0].slot_id;
  memcpy(bad + 20, recs, 2 * sizeof(IdentityRec));
  crc = crc32(bad, kCatalogSize - 4);
  memcpy(bad + kCatalogSize - 4, &crc, 4);
  check(!rejected.restore(bad, sizeof bad), "重复 slot 记录被拒");
  memcpy(bad, blob, sizeof bad);
  memset(bad + 20 + offsetof(IdentityRec, name), 'x', sizeof recs[0].name);
  crc = crc32(bad, kCatalogSize - 4);
  memcpy(bad + kCatalogSize - 4, &crc, 4);
  check(!rejected.restore(bad, sizeof bad), "未以 NUL 结尾的名字被拒");

  // 与 SEP 对账：数量不同清空目录；相同保留。
  check(!restored.reconcile(2) && restored.count() == 2, "SEP 模板数与目录一致时保留");
  check(restored.reconcile(0) && restored.count() == 0, "SEP 被清空（删密码）时目录一并清空");
  check(!restored.reconcile(0), "空目录对账不再变化");

  // 显示状态关闭取消待定注册。
  check(restored.enroll_begin(501, uuid1, "a", &slot) == 0 && restored.pending(),
        "准备一个待定注册");
  restored.set_display_on(false);
  check(!restored.pending() && restored.active_op() == kOpIdle, "关屏取消待定注册");
}

static void test_keybag_bio_unlock() {
  using namespace idroid::sep;
  uint8_t seed[kKeySize];
  for (size_t i = 0; i < kKeySize; ++i) seed[i] = static_cast<uint8_t>(0x31 + i);
  RootKeys root;
  derive_root(seed, root);

  Keybag kb;
  const uint8_t salt[kPasscodeSaltSize] = {7, 6, 5, 4, 3, 2, 1, 0, 0, 1, 2, 3, 4, 5, 6, 7};
  const uint8_t pwd[] = {'p', 'a', 's', 's', '1', '2'};
  check(kb.set_passcode(root, nullptr, 0, pwd, sizeof pwd, 10, salt) == kOk,
        "keybag：设置密码");
  check(kb.arm_bio_unlock(20, 30) == kAuthFailed, "未首次解锁、未锁屏时不能布置 BioUnlocked");

  check(kb.unlock(root, pwd, sizeof pwd, 20) == kOk && !kb.locked() && kb.unlocked_since_boot(),
        "keybag：密码首次解锁");
  check(kb.arm_bio_unlock(21, 30) == kAuthFailed, "未锁屏时不能布置 BioUnlocked");
  check(kb.lock(0) == kOk && kb.locked() && kb.device_state_sls(22) == 1 &&
            kb.state_ss(22) == 5 && kb.lock_state(22) == 5,
        "keybag：锁屏回到 sls=1 ss=5 lock_state=5");

  check(kb.arm_bio_unlock(23, 0) == kAuthFailed, "TTL=0 不能布置 BioUnlocked");
  check(kb.arm_bio_unlock(23, 30) == kOk && kb.bio_armed(), "keybag：布置 BioUnlocked 成功");
  check(kb.device_state_sls(24) == 7, "BioUnlocked 期间 sls=7");
  check(kb.state_ss(24) == (5 | 0x10), "BioUnlocked 期间 ss 带 0x10 位");
  check(kb.lock_state(24) == (5 | 0x10), "BioUnlocked 期间 lock_state 带 bit4");
  check(kb.locked() && kb.device_state_sls(24 + 30) == 1 && kb.state_ss(24 + 30) == 5 &&
            kb.lock_state(24 + 30) == 5,
        "超过 TTL 后回到 sls=1（不消费令牌也不解锁）");

  // 重新布置后用空密码消费一次。
  check(kb.arm_bio_unlock(60, 30) == kOk && kb.device_state_sls(61) == 7,
        "keybag：再次布置 BioUnlocked");
  check(kb.unlock(root, nullptr, 0, 61) == kOk && !kb.locked() && kb.unlocked_since_boot() &&
            kb.failed_attempts() == 0 && !kb.bio_armed(),
        "keybag：空密码令牌解锁成功并清除令牌");
  check(kb.device_state_sls(61) == 0 && kb.state_ss(61) == 4 && kb.lock_state(61) == 4,
        "keybag：令牌消费后 sls=0 ss=4 lock_state=4");
  check(kb.unlock(root, nullptr, 0, 61) == kOk && !kb.locked() && kb.failed_attempts() == 0,
        "keybag：已解锁时重复空密码解锁是幂等成功，不重新锁屏");
  check(kb.unlock(root, pwd, sizeof pwd, 62) == kOk, "正常密码解锁仍然成功");

  // 令牌只能用一次：回到锁定但不再布置时，空密码必须失败并计入失败。
  check(kb.lock(0) == kOk && kb.unlock(root, nullptr, 0, 63) == kAuthFailed &&
            kb.failed_attempts() == 1 && kb.backoff_seconds(63) == 0,
        "keybag：未布置令牌时空密码失败并计入失败计数");
  check(kb.unlock(root, pwd, sizeof pwd, 64) == kOk && kb.failed_attempts() == 0,
        "keybag：失败一次后正确密码仍可解锁并清零计数");
  check(kb.lock(0) == kOk, "keybag：再次锁屏");

  // 连续失败 5 次进入退避：退避期间不能布置 BioUnlocked。
  for (uint32_t i = 0; i < 5; ++i) {
    (void)kb.unlock(root, reinterpret_cast<const uint8_t*>("bad!"), 4, 100 + i);
  }
  check(kb.failed_attempts() == 5 && kb.backoff_seconds(104) == kLockoutSeconds,
        "keybag：5 次失败进入 60 秒退避");
  check(kb.arm_bio_unlock(106, 30) == kAuthFailed && !kb.bio_armed(),
        "退避期间不能布置 BioUnlocked");
  check(kb.unlock(root, pwd, sizeof pwd, 106 + kLockoutSeconds) == kOk,
        "退避结束后正确密码解锁成功");

  // 布置后锁屏/改密/删除密码都会撤销令牌。
  check(kb.lock(0) == kOk && kb.arm_bio_unlock(200, 30) == kOk && kb.bio_armed(),
        "准备一个已布置的 BioUnlocked 令牌");
  check(kb.lock(0) == kOk && !kb.bio_armed(), "锁屏撤销 BioUnlocked 令牌");
  check(kb.unlock(root, pwd, sizeof pwd, 201) == kOk && kb.lock(0) == kOk &&
            kb.arm_bio_unlock(202, 30) == kOk,
        "再布置一次 BioUnlocked 令牌");
  check(kb.set_passcode(root, pwd, sizeof pwd, nullptr, 0, 203) == kOk && !kb.bio_armed() &&
            !kb.passcode_set() && kb.device_state_sls(203) == 3,
        "删除密码撤销 BioUnlocked 令牌并回到无密码状态");

  // 持久化记录不含 BioUnlocked：恢复/重启后必须重新布置。
  check(kb.set_passcode(root, nullptr, 0, pwd, sizeof pwd, 1100, salt) == kOk,
        "重新设置密码");
  check(kb.unlock(root, pwd, sizeof pwd, 1101) == kOk && kb.lock(0) == kOk &&
            kb.arm_bio_unlock(1102, 30) == kOk,
        "锁屏后布置 BioUnlocked");
  uint8_t rec[Keybag::kPersistSize];
  kb.persist(root, 1103, rec);
  Keybag restored;
  check(restored.restore(root, rec, sizeof rec, 1103) && restored.locked() &&
            !restored.bio_armed() && restored.device_state_sls(1104) == 1,
        "重启恢复后回到普通锁定（sls=1），没有残留 BioUnlocked");

  // 失败计数达到上限后不能布置 BioUnlocked。
  Keybag tired;
  check(tired.set_passcode(root, nullptr, 0, pwd, sizeof pwd, 10, salt) == kOk &&
            tired.unlock(root, pwd, sizeof pwd, 11) == kOk && tired.lock(0) == kOk,
        "准备一个已首次解锁并锁定的 keybag");
  for (uint32_t i = 0; i < kMaxPasscodeAttempts; ++i) {
    (void)tired.unlock(root, reinterpret_cast<const uint8_t*>("bad!"), 4, 12 + i * 4000);
  }
  check(tired.failed_attempts() == kMaxPasscodeAttempts &&
            tired.arm_bio_unlock(12 + kMaxPasscodeAttempts * 4000 + 10, 30) == kAuthFailed,
        "失败次数达到上限后拒绝布置 BioUnlocked");
}

int main() {
  test_model();
  test_keybag_bio_unlock();
  printf("BIOMETRIC_TESTS_DONE failures=%d\n", failures);
  return failures ? 1 : 0;
}
