package app.sandblast.patches.fps

import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.rawResourcePatch
import app.sandblast.patches.shared.AbiSites
import app.sandblast.patches.shared.NativeSite
import app.sandblast.patches.shared.applyNativeSites
import app.sandblast.patches.shared.Constants

/**
 * Sand Blast (com.inspiredsquare.sand.blast) v190 — FPS unlock.
 *
 * The game is Unity IL2CPP: all frame-rate logic lives in libil2cpp.so. The DEX layer
 * is ad-SDK glue, so a bytecodePatch cannot reach it — a rawResourcePatch is required,
 * which also forces ResourceMode.RAW_ONLY so root/lib/arm64-v8a/libil2cpp.so exists on disk.
 *
 * Four call sites in libil2cpp.so load 0x3C (60) into w0 and then call
 * UnityEngine.Application.set_targetFrameRate (RVA 0x02096CB0). Each site's 16-byte
 * instruction window was verified to occur exactly once in the v190 arm64-v8a library.
 *
 * Patch: replace the `mov w0, #60` (80 07 80 52) with `mov w0, #<fps>` so the game
 * requests the chosen frame rate from the Unity engine.
 *
 * Callers 5 (0x01730b64) and 6 (0x017482dc) pass a variable (w19/w20) and belong to
 * the debug menu / game-internal logic — they are deliberately left untouched.
 */
@Suppress("unused")
val sandBlastFpsPatch = rawResourcePatch(
    name = "FPS unlock",
    description = "Unlocks the frame rate in Sand Blast. Choose 30, 60, 90, 120 or 144 fps.",
    default = true,
) {
    compatibleWith(Constants.COMPATIBILITY_SAND_BLAST)

    // ── options ──────────────────────────────────────────────────────────────
    val fps = intOption(
        key = "fps",
        default = 60,
        values = mapOf(
            "30 fps" to 30,
            "60 fps" to 60,
            "90 fps" to 90,
            "120 fps" to 120,
            "144 fps" to 144,
        ),
        title = "Target frame rate",
        description = "The frame rate the game requests from the Unity engine.",
    )

    val disableVsync = booleanOption(
        key = "disableVsync",
        default = false,
        title = "Disable VSync",
        description = "Forces VSync off so the chosen frame rate is not capped by the display refresh rate. " +
            "RISK: may cause screen tearing or rendering glitches on some devices.",
    )

    execute {
        val chosenFps = fps.value ?: 60

        // movz w0, #imm16  →  0x52800000 | (imm16 << 5)
        val movzWord = 0x52800000 or (chosenFps shl 5)
        val movzBytes = byteArrayOf(
            (movzWord and 0xFF).toByte(),
            ((movzWord shr 8) and 0xFF).toByte(),
            ((movzWord shr 16) and 0xFF).toByte(),
            ((movzWord shr 24) and 0xFF).toByte(),
        )
        val movzHex = movzBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        // Verify windows (16 bytes = 4 instructions). Only the first 4 bytes (mov w0,#60)
        // are replaced; the remaining 12 bytes stay as-is.
        val sites = listOf(
            NativeSite(
                label = "caller 0x011175c8 -> set_targetFrameRate (mov w0,#60)",
                verifyHex = "80078052e1031faaba3d9494a00240f9",
                replacementHex = movzHex + "e1031faaba3d9494a00240f9",
            ),
            NativeSite(
                label = "caller 0x01148500 -> set_targetFrameRate (mov w0,#60)",
                verifyHex = "80078052e1031faaec393d94000340f9",
                replacementHex = movzHex + "e1031faaec393d94000340f9",
            ),
            NativeSite(
                label = "caller 0x012c7d84 -> set_targetFrameRate (mov w0,#60)",
                verifyHex = "80078052e1031faacb3b3794e00313aa",
                replacementHex = movzHex + "e1031faacb3b3794e00313aa",
            ),
            NativeSite(
                label = "caller 0x016eae60 -> set_targetFrameRate (mov w0,#60)",
                verifyHex = "80078052e1031faa94af2694a00240f9",
                replacementHex = movzHex + "e1031faa94af2694a00240f9",
            ),
        )

        applyNativeSites(
            patchName = "Sand Blast FPS unlock (v190)",
            abiSites = listOf(
                AbiSites(
                    abi = "arm64-v8a",
                    sites = sites,
                ),
            ),
        )

        // ── optional VSync disable ───────────────────────────────────────────
        if (disableVsync.value == true) {
            // Caller 1 already loads wzr (0) — skip.
            // Callers 2, 3, 4 load from a field/sp — replace with mov w0, wzr.
            val vsyncSites = listOf(
                NativeSite(
                    label = "vSync caller 0x016e75f4 — replace ldr w0,[x19,#0x24] with mov w0,wzr",
                    verifyHex = "602640b9e1031faae8ff2694800240f9",
                    replacementHex = "e0031f2ae1031faae8ff2694800240f9",
                ),
                NativeSite(
                    label = "vSync caller 0x01730a48 — replace ldr w0,[sp,#0xc] with mov w0,wzr",
                    verifyHex = "e00f40b9e1031faad3da2594e0330091",
                    replacementHex = "e0031f2ae1031faad3da2594e0330091",
                ),
                NativeSite(
                    label = "vSync caller 0x017482bc — replace ldr w0,[x19,#0x28] with mov w0,wzr",
                    verifyHex = "b56a44f9602a40b9b67c2594800240f9",
                    replacementHex = "b56a44f9e0031f2ab67c2594800240f9",
                ),
            )

            applyNativeSites(
                patchName = "Sand Blast VSync disable (v190)",
                abiSites = listOf(
                    AbiSites(
                        abi = "arm64-v8a",
                        sites = vsyncSites,
                    ),
                ),
            )
        }
    }
}
