package com.example

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

enum class StoreSource(val displayLabel: String) {
    APKPURE("APKPure"),
    GOOGLE_PLAY("Google Play"),
    GALAXY_STORE("Galaxy Store"),
    AMAZON_APPSTORE("Amazon Appstore"),
    AURORA_STORE("Aurora Store"),
    DIRECT_INSTALL("Direct APK Install")
}

object StoreUpdateHelper {
    const val APKPURE_PACKAGE = "com.apkpure.aegon"
    const val GOOGLE_PLAY_PACKAGE = "com.android.vending"
    private const val GALAXY_STORE_PACKAGE = "com.sec.android.app.samsungapps"
    private const val AMAZON_APPSTORE_PACKAGE = "com.amazon.venezia"
    private const val AURORA_STORE_PACKAGE = "com.aurora.store"

    fun buildApkpureWebUrl(packageId: String = BuildConfig.APPLICATION_ID): String =
        "https://apkpure.com/p/${Uri.encode(packageId)}"

    fun resolveInstallerLabel(installerPackageName: String?): String = when (installerPackageName?.trim()) {
        APKPURE_PACKAGE -> StoreSource.APKPURE.displayLabel
        GOOGLE_PLAY_PACKAGE -> StoreSource.GOOGLE_PLAY.displayLabel
        GALAXY_STORE_PACKAGE -> StoreSource.GALAXY_STORE.displayLabel
        AMAZON_APPSTORE_PACKAGE -> StoreSource.AMAZON_APPSTORE.displayLabel
        AURORA_STORE_PACKAGE -> StoreSource.AURORA_STORE.displayLabel
        null, "" -> StoreSource.DIRECT_INSTALL.displayLabel
        else -> installerPackageName
    }

    @Suppress("DEPRECATION")
    fun getInstallerPackageName(context: Context): String? = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            pm.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()
}
