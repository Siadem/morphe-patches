package app.sandblast.patches.money

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.rawResourcePatch
import app.morphe.patcher.patch.stringOption
import app.sandblast.patches.shared.AbiSites
import app.sandblast.patches.shared.Constants
import app.sandblast.patches.shared.NativeSite
import app.sandblast.patches.shared.applyNativeSites

/**
 * Sand Blast (com.inspiredsquare.sand.blast) v190 — money.
 *
 * The balance lives in the IL2CPP-managed `UserProfile` class
 * (`_currency_k__BackingField` at object offset 0xC8), persisted by
 * `DatabaseManager.saveUserProfileData`, which serializes the profile with
 * Newtonsoft.Json (`JsonConvert.SerializeObject`) into PlayerPrefs under the
 * key "UserProfileData". All logic is in `libil2cpp.so`, so this is a
 * `rawResourcePatch` like the FPS patch, sharing [applyNativeSites].
 *
 * `UserProfile.SubtractCurrency(int)` (RVA 0x0140FE24) reads the field into
 * w21, returns `oldBalance >= cost`, plays the spend sound, then stores
 * `field - cost`. Simply NOP-ing that store is NOT enough: when the real
 * balance is low the function returns false before ever reaching the store.
 *
 * Spend modes:
 * - `free` (default): `SubtractCurrency` immediately returns true
 *   (`mov w0,#1; ret`). Every spend succeeds, nothing is deducted, no sound.
 * - `keepSound`: the balance load into w21 is replaced with
 *   `movz w21,#0x7FFF0000`, so the >= check passes, the spend sound still
 *   plays, and the deduction store is NOP-ed out. Returns true.
 * - `off`: spends behave normally.
 *
 * The displayed-balance option patches the `currency` getter
 * (RVA 0x0140FA18, an 8-byte leaf: `ldr w0,[x0,#0xc8]; ret`) to return a
 * constant. Only values encodable as a single `movz w0,#imm16,lsl#16` fit
 * the 8-byte getter, so the offered values are multiples of 65536 far below
 * INT_MAX (exact 99,999,999 / 500,000,000 would need movz+movk+ret = 12
 * bytes and would corrupt the adjacent setter).
 *
 * NOTE: Newtonsoft's default contract serializes the public `currency`
 * property through its getter, so a patched getter value is what gets
 * written into the saved "UserProfileData" JSON and becomes the real field
 * on next load.
 */
@Suppress("unused")
val sandBlastMoneyPatch = rawResourcePatch(
    name = "Unlimited money",
    description = "Sand Blast currency: spends always succeed and the displayed balance can be raised. " +
        "Spend mode 'free' deducts nothing and plays no sound; 'keepSound' still plays the spend sound.",
    default = true,
) {
    compatibleWith(Constants.COMPATIBILITY_SAND_BLAST)

    val spendMode = stringOption(
        key = "spendMode",
        default = "free",
        values = mapOf(
            "free" to "free",
            "keepSound" to "keepSound",
            "off" to "off",
        ),
        title = "Spend mode",
        description = "free: every spend succeeds, nothing is deducted, no spend sound. " +
            "keepSound: every spend succeeds, nothing is deducted, spend sound still plays. " +
            "off: spends behave normally.",
        required = true,
    )

    val balance = intOption(
        key = "balance",
        default = 99942400,
        values = mapOf(
            "off (real balance)" to 0,
            "99,942,400 (approx. 100M)" to 99942400,
            "499,974,144 (approx. 500M)" to 499974144,
        ),
        title = "Displayed balance",
        description = "Constant returned by the currency getter. Values are multiples of 65536 " +
            "(single-instruction encoding) far below INT_MAX so reward additions cannot overflow.",
    )

    execute {
        // ── spend mode ───────────────────────────────────────────────────────
        when (spendMode.value) {
            "free" -> {
                // mov w0,#1 ; ret ; nop ; nop over SubtractCurrency's prologue.
                applyNativeSites(
                    patchName = "Sand Blast money free-spend (v190)",
                    abiSites = listOf(
                        AbiSites(
                            abi = "arm64-v8a",
                            sites = listOf(
                                NativeSite(
                                    label = "UserProfile.SubtractCurrency early-return true",
                                    verifyHex = "fe0f1df8f65701a9f44f02a915c840b9",
                                    replacementHex = "20008052c0035fd61f2003d51f2003d5",
                                ),
                            ),
                        ),
                    ),
                )
            }

            "keepSound" -> {
                // Site 1: ldr w21,[x0,#0xc8] (4th prologue instruction) ->
                // mov w21,#0x7FFF0000, so the balance>=cost check passes and the
                // code still reaches the PlaySound call.
                // Site 2: NOP the deduction store str w8,[x19,#0xc8] @ 0x0140FE94.
                // The return value is cset from the (patched) w21/w20 compare -> true.
                applyNativeSites(
                    patchName = "Sand Blast money keepSound (v190)",
                    abiSites = listOf(
                        AbiSites(
                            abi = "arm64-v8a",
                            sites = listOf(
                                NativeSite(
                                    label = "SubtractCurrency balance load -> movz w21,#0x7fff0000 (sound preserved)",
                                    verifyHex = "fe0f1df8f65701a9f44f02a915c840b9",
                                    replacementHex = "fe0f1df8f65701a9f44f02a9f5ffaf52",
                                ),
                                NativeSite(
                                    label = "SubtractCurrency deduction store -> nop",
                                    verifyHex = "a7eeff9768ca40b90801144b68ca00b9",
                                    replacementHex = "a7eeff9768ca40b90801144b1f2003d5",
                                ),
                            ),
                        ),
                    ),
                )
            }

            "off" -> {
                // No spend patching.
            }

            else -> throw PatchException("Unknown spendMode '${spendMode.value}'")
        }

        // ── displayed balance (currency getter) ──────────────────────────────
        val chosenBalance = balance.value ?: 0
        if (chosenBalance != 0) {
            require(chosenBalance and 0xFFFF == 0) {
                "balance $chosenBalance is not a multiple of 65536 and cannot be encoded in the 8-byte getter"
            }
            require(chosenBalance > 0) { "balance $chosenBalance must be positive" }

            // movz w0, #(balance >> 16), lsl #16  ->  0x52800000 | (1<<21) | (imm16<<5)
            val imm16 = chosenBalance ushr 16
            val movzWord = 0x52800000 or (1 shl 21) or (imm16 shl 5)
            val movzHex = byteArrayOf(
                (movzWord and 0xFF).toByte(),
                ((movzWord shr 8) and 0xFF).toByte(),
                ((movzWord shr 16) and 0xFF).toByte(),
                ((movzWord shr 24) and 0xFF).toByte(),
            ).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

            // 40-byte window starting at the getter (0x0140FA18). The plain
            // 16-byte getter+setter window occurs twice in this library
            // (a sibling class has identical int property pairs); 40 bytes
            // (currency get/set + bnr get/set + ints get) is unique.
            // Only the first 8 bytes (the getter itself) are replaced.
            applyNativeSites(
                patchName = "Sand Blast displayed balance (v190)",
                abiSites = listOf(
                    AbiSites(
                        abi = "arm64-v8a",
                        sites = listOf(
                            NativeSite(
                                label = "UserProfile.currency getter -> movz w0,#$chosenBalance",
                                verifyHex = "00c840b9c0035fd601c800b9c0035fd600cc40b9c0035fd601cc00b9c0035fd600d040b9c0035fd6",
                                replacementHex = movzHex + "c0035fd6" +
                                    "01c800b9c0035fd600cc40b9c0035fd601cc00b9c0035fd600d040b9c0035fd6",
                            ),
                        ),
                    ),
                ),
            )
        }
    }
}
