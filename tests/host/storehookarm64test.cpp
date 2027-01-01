// SPDX-License-Identifier: GPL-3.0-or-later
// Host unit tests for guest/storehooks/arm64_hook_pc.h: which arm64 symbols may be
// handed to MSHookFunction, and which thin thunks are followed to the real body.
// This is the check inject_store26.m runs before every inline hook (build 2498
// looped between hook and trampoline on short arm64e stubs; 2499 turned the hooks
// off; 2500 turns them back on behind this check).
#include "../../guest/storehooks/arm64_hook_pc.h"

#include <cassert>
#include <cstdint>
#include <cstdio>

namespace {

constexpr uint32_t kNop = 0xd503201fu;
constexpr uint32_t kStp = 0xa9bf7bfdu;   /* stp x29, x30, [sp, #-16]! */
constexpr uint32_t kRet = 0xd65f03c0u;   /* ret */
constexpr uint32_t kRetAA = 0xd65f0fffu;
constexpr uint32_t kRetAB = 0xd65f0bffu;
constexpr uint32_t kBrX0 = 0xd61f0000u;  /* br x0 */
constexpr uint32_t kMovX1Zero = 0xd2800001u; /* mov x1, #0 */
constexpr uint32_t kBlrX8 = 0xd63f0100u; /* blr x8 */

uint32_t branch(uint64_t pc, uint64_t target)
{
	int64_t delta = (int64_t)(target - pc);
	assert((delta & 3) == 0);
	return 0x14000000u | ((uint32_t)(delta >> 2) & 0x03ffffffu);
}

void testBranchAndRetEncodings()
{
	assert(rw_arm64_is_branch_or_ret(0x14000000u)); /* b .+0 */
	assert(rw_arm64_is_branch_or_ret(kRet));
	assert(rw_arm64_is_branch_or_ret(kRetAA));
	assert(rw_arm64_is_branch_or_ret(kRetAB));
	assert(rw_arm64_is_branch_or_ret(kBrX0));
	assert(rw_arm64_is_branch_or_ret(0xd65f0000u)); /* ret x0 */
	assert(!rw_arm64_is_branch_or_ret(kNop));
	assert(!rw_arm64_is_branch_or_ret(kStp));
	assert(!rw_arm64_is_branch_or_ret(kMovX1Zero));
	assert(!rw_arm64_is_branch_or_ret(kBlrX8));
}

void testDecodeBranchForwardAndBack()
{
	uint64_t target = 0;
	assert(rw_arm64_decode_b(0x1000u, branch(0x1000u, 0x1020u), &target));
	assert(target == 0x1020u);
	assert(rw_arm64_decode_b(0x1000u, branch(0x1000u, 0x0ff8u), &target));
	assert(target == 0x0ff8u);
	assert(!rw_arm64_decode_b(0x1000u, kNop, &target));
	assert(!rw_arm64_decode_b(0x1000u, 0x14000000u, nullptr));
}

void testStraightEntryIsUsedAsIs()
{
	uint32_t code[4] = { kStp, kNop, kNop, kNop };
	const uint64_t pc = 0x100000000ULL;
	uint64_t out = 0;
	bool followed = true;
	assert(rw_arm64_safe_for_mshook(code, 4));
	assert(rw_arm64_pick_hook_pc(pc, code, 4, &out, &followed));
	assert(out == pc && !followed);
}

void testShortStubIsRefused()
{
	/* A two-instruction body cannot be relocated: ret inside the first four. */
	uint32_t code[4] = { kNop, kRet, kNop, kNop };
	uint64_t out = 0;
	bool followed = true;
	assert(!rw_arm64_safe_for_mshook(code, 4));
	assert(!rw_arm64_pick_hook_pc(0x1000u, code, 4, &out, &followed));
	/* Branch-register stubs are refused too, not followed. */
	uint32_t brstub[4] = { kBrX0, kNop, kNop, kNop };
	assert(!rw_arm64_pick_hook_pc(0x1000u, brstub, 4, &out, &followed));
	/* A lone ret is not a thunk either. */
	uint32_t retonly[4] = { kRet, kNop, kNop, kNop };
	assert(!rw_arm64_pick_hook_pc(0x1000u, retonly, 4, &out, &followed));
}

void testPlainBranchThunkIsFollowed()
{
	const uint64_t pc = 0x100000000ULL;
	const uint64_t target = pc + 0x4000ULL;
	uint32_t code[4] = { branch(pc, target), kNop, kNop, kNop };
	uint64_t out = 0;
	bool followed = false;
	assert(!rw_arm64_safe_for_mshook(code, 4));
	assert(rw_arm64_pick_hook_pc(pc, code, 4, &out, &followed));
	assert(out == target && followed);
}

void testMovBranchThunkIsFollowed()
{
	/* MGCopyAnswer on iOS 26+: mov x1, #0; b <MGCopyAnswer_internal> */
	const uint64_t pc = 0x100000000ULL;
	const uint64_t target = pc + 0x8000ULL;
	uint32_t code[4] = { kMovX1Zero, branch(pc + 4ULL, target), kNop, kNop };
	uint64_t out = 0;
	bool followed = false;
	assert(rw_arm64_pick_hook_pc(pc, code, 4, &out, &followed));
	assert(out == target && followed);
	/* The pair only counts when the second word really is a branch. */
	uint32_t broken[4] = { kMovX1Zero, kRet, kNop, kNop };
	assert(!rw_arm64_pick_hook_pc(pc, broken, 4, &out, &followed));
}

void testDegenerateArguments()
{
	uint32_t code[4] = { kNop, kNop, kNop, kNop };
	uint64_t out = 0;
	bool followed = true;
	assert(!rw_arm64_pick_hook_pc(0, code, 4, &out, &followed));
	assert(!rw_arm64_pick_hook_pc(0x1000u, nullptr, 4, &out, &followed));
	assert(!rw_arm64_pick_hook_pc(0x1000u, code, 4, nullptr, &followed));
	assert(!rw_arm64_pick_hook_pc(0x1000u, code, 0, &out, &followed));
	assert(!rw_arm64_safe_for_mshook(code, 3));
	assert(!rw_arm64_safe_for_mshook(nullptr, 4));
}

} // namespace

int main()
{
	testBranchAndRetEncodings();
	testDecodeBranchForwardAndBack();
	testStraightEntryIsUsedAsIs();
	testShortStubIsRefused();
	testPlainBranchThunkIsFollowed();
	testMovBranchThunkIsFollowed();
	testDegenerateArguments();
	printf("storehookarm64test: 7 groups ok\n");
	return 0;
}
