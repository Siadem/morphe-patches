package app.sandblast.patches.shared

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.ResourcePatchContext
import kotlin.io.readBytes
import kotlin.io.writeBytes

internal class NativeSite(
    val label: String,
    val verifyHex: String,
    replacementHex: String,
) {
    val verifyBytes: ByteArray = hexBytes(verifyHex)
    val replacementBytes: ByteArray = hexBytes(replacementHex)

    init {
        require(verifyBytes.isNotEmpty()) { "$label: empty verify pattern" }
        require(replacementBytes.isNotEmpty()) { "$label: empty replacement" }
        require(replacementBytes.size <= verifyBytes.size) {
            "$label: replacement is ${replacementBytes.size} B but the verify window is " +
                "${verifyBytes.size} B"
        }
    }
}

internal class AbiSites(
    val abi: String,
    val sites: List<NativeSite>,
) {
    init {
        require(abi.isNotBlank()) { "empty ABI name" }
        require(sites.isNotEmpty()) { "$abi: no native sites supplied" }
    }

    val libPath: String get() = "lib/$abi/libil2cpp.so"
}

internal fun ResourcePatchContext.applyNativeSites(
    patchName: String,
    abiSites: List<AbiSites>,
) {
    require(abiSites.isNotEmpty()) { "$patchName: no ABI site sets supplied" }

    val applied = mutableListOf<String>()
    val missing = mutableListOf<String>()

    for (set in abiSites) {
        val lib = runCatching { get(set.libPath, true) }.getOrNull()
        if (lib == null || !lib.exists() || !lib.isFile) {
            missing += set.abi
            println("$patchName: ${set.libPath} not shipped in this APK — skipping ${set.abi}.")
            continue
        }
        applyToLib(patchName, set, lib)
        applied += set.abi
    }

    if (applied.isEmpty()) {
        throw PatchException(
            "$patchName: lib/arm64-v8a/libil2cpp.so is not present in this APK — " +
                "nothing was patched. Feed the full Sand Blast APK (base + split_config.arm64_v8a) " +
                "to Morphe, not a base-only APK.",
        )
    }

    println(
        "$patchName: patched ABI(s) ${applied.joinToString()}" +
            if (missing.isEmpty()) "." else "; not shipped: ${missing.joinToString()}.",
    )
}

private fun applyToLib(patchName: String, set: AbiSites, lib: java.io.File) {
    val bytes = lib.readBytes()
    println("$patchName [${set.abi}]: ${lib.name} is ${bytes.size} bytes; resolving ${set.sites.size} site(s).")

    val resolved = set.sites.map { site -> site to indexOfUnique(patchName, set.abi, lib, bytes, site) }

    for ((site, offset) in resolved) {
        site.replacementBytes.copyInto(bytes, offset, 0, site.replacementBytes.size)
        println(
            "$patchName [${set.abi}]: ${site.label} @ file 0x${offset.toString(16)} — " +
                "wrote ${site.replacementBytes.size} B over a ${site.verifyBytes.size} B " +
                "uniquely-verified window.",
        )
    }

    lib.writeBytes(bytes)
    check(lib.length() == bytes.size.toLong()) {
        "$patchName [${set.abi}]: ${lib.name} length changed during patching — the edit must be in place."
    }
}

private fun indexOfUnique(
    patchName: String,
    abi: String,
    lib: java.io.File,
    haystack: ByteArray,
    site: NativeSite,
): Int {
    var first = -1
    var hits = 0
    val last = haystack.size - site.verifyBytes.size
    var i = 0
    while (i <= last) {
        if (haystack[i] == site.verifyBytes[0] && regionMatches(haystack, i, site.verifyBytes)) {
            hits++
            if (first < 0) first = i
            if (hits > 1) break
        }
        i++
    }

    if (hits != 1) {
        throw PatchException(
            "$patchName [$abi]: ${site.label} — verify window ${site.verifyHex} occurs " +
                "$hits time(s) in ${lib.name} (${haystack.size} bytes); exactly 1 is " +
                "required. 0 hits means this app build is not v190 (or the wrong ABI is " +
                "being patched), >1 means the window is ambiguous — refusing to patch.",
        )
    }
    return first
}

private fun regionMatches(buffer: ByteArray, offset: Int, needle: ByteArray): Boolean {
    for (k in needle.indices) {
        if (buffer[offset + k] != needle[k]) return false
    }
    return true
}

internal fun hexBytes(hex: String): ByteArray {
    val clean = hex.removePrefix("0x").replace(" ", "").replace("\n", "").replace("\t", "")
    require(clean.length % 2 == 0) { "hex string must have an even length: '$hex'" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
