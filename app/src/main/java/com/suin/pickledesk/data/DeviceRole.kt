package com.suin.pickledesk.data

import android.os.Build

object DeviceRole {
    val isDocked: Boolean =
        Build.BRAND.equals("Phh", ignoreCase = true) ||
            Build.MODEL.startsWith("Phh-Treble") ||
            Build.MODEL.startsWith("Phh_Treble") ||
            Build.PRODUCT == "lineage_arm64_bvS"
}
