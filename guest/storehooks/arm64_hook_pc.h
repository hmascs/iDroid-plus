// SPDX-License-Identifier: GPL-3.0-or-later
/*
 * arm64 instruction inspection for the inline hooks in inject_store26.m.
 *
 * MSHookFunction (ElleKit's CydiaSubstrate) rewrites the first bytes of a function.
 * A short arm64e stub -- a lone branch, or the `mov x1, #0; b <target>` thunk
 * MGCopyAnswer uses -- leaves too little to relocate: in the 2498 build the guest
 * daemons jumped between the hook and the trampoline until the stack overflowed
 * (signal 11 in accountsd, amsaccountsd, amsengagementd, appstored, itunesstored,
 * akd).  These helpers decide whether a symbol may be handed to MSHookFunction,
 * following a thin thunk to the real body when there is one.
 *
 * Kept as a header without iOS types so tests/host/storehookarm64test.cpp runs the
 * same code on the build host.
 */
#ifndef IDROID_STOREHOOK_ARM64_HOOK_PC_H
#define IDROID_STOREHOOK_ARM64_HOOK_PC_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

static inline __attribute__((unused)) bool
rw_arm64_is_branch_or_ret(uint32_t insn)
{
	if ((insn & 0xfc000000u) == 0x14000000u) {
		return true; /* B <imm26> */
	}
	if ((insn & 0xfffffc1fu) == 0xd61f0000u || (insn & 0xfffffc1fu) == 0xd65f0000u) {
		return true; /* BR / RET Xn */
	}
	if (insn == 0xd65f0fffu || insn == 0xd65f0bffu) {
		return true; /* RETAA / RETAB */
	}
	return false;
}

static inline __attribute__((unused)) bool
rw_arm64_decode_b(uint64_t pc, uint32_t insn, uint64_t *out_target)
{
	if ((insn & 0xfc000000u) != 0x14000000u || out_target == NULL) {
		return false;
	}
	int32_t imm26 = (int32_t)(insn & 0x03ffffffu);
	if ((imm26 & 0x02000000) != 0) {
		imm26 |= (int32_t)0xfc000000u;
	}
	*out_target = pc + (uint64_t)((int64_t)imm26 << 2);
	return true;
}

static inline __attribute__((unused)) bool
rw_arm64_safe_for_mshook(const uint32_t *insns, size_t count)
{
	if (insns == NULL || count < 4u) {
		return false;
	}
	for (size_t i = 0u; i < 4u; i++) {
		if (rw_arm64_is_branch_or_ret(insns[i])) {
			return false;
		}
	}
	return true;
}

/*
 * Pick the address to hook: the symbol itself when its first four instructions are
 * straight-line code, or the target of a thin thunk -- a plain `b <target>`, or
 * `mov x1, #0; b <target>` as MGCopyAnswer is on iOS 26+.  *out_followed_thunk says
 * that *out_pc is not the symbol passed in (on arm64e the caller has to sign the
 * target again before giving it to MSHookFunction).
 */
static inline __attribute__((unused)) bool
rw_arm64_pick_hook_pc(
    uint64_t sym_pc,
    const uint32_t *sym_insns,
    size_t sym_count,
    uint64_t *out_pc,
    bool *out_followed_thunk)
{
	if (out_followed_thunk != NULL) {
		*out_followed_thunk = false;
	}
	if (sym_pc == 0ULL || sym_insns == NULL || sym_count == 0u || out_pc == NULL) {
		return false;
	}
	if (sym_count >= 4u && rw_arm64_safe_for_mshook(sym_insns, sym_count)) {
		*out_pc = sym_pc;
		return true;
	}
	/* MGCopyAnswer on iOS 26 is an 8-byte thunk: mov x1, #0; b <MGCopyAnswer_internal> */
	if (sym_count >= 2u && sym_insns[0] == 0xd2800001u &&
	    rw_arm64_decode_b(sym_pc + 4ULL, sym_insns[1], out_pc)) {
		if (out_followed_thunk != NULL) {
			*out_followed_thunk = true;
		}
		return true;
	}
	/* A bare `b <target>` thunk. */
	if (rw_arm64_decode_b(sym_pc, sym_insns[0], out_pc)) {
		if (out_followed_thunk != NULL) {
			*out_followed_thunk = true;
		}
		return true;
	}
	return false;
}

#endif /* IDROID_STOREHOOK_ARM64_HOOK_PC_H */
