package app.sandblast.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    val COMPATIBILITY_SAND_BLAST = Compatibility(
        name = "Sand Blast",
        packageName = "com.inspiredsquare.sand.blast",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF9800,
        targets = listOf(
            AppTarget(version = "190"),
        ),
    )
}
