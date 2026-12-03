package com.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri

enum class StoreSource(val displayLabel: String) {
    APKPURE("APKPure"),
    GOOGLE_PLAY("Google Play"),
    GALAXY_STORE("Galaxy Store"),
    AMAZON_APPSTORE("Amazon Appstore"),
    AURORA_STORE("Aurora Store"),
    DIRECT_INSTALL("Direct APK Install")
}

data class StoreLaunchOutcome(
    val opened: Boolean,
    val message: String
)

object StoreUpdateHelper {
    const val APKPURE_PACKAGE = "com.apkpure.aegon"
    const val GOOGLE_PLAY_PACKAGE = "com.android.vending"
    private const val GALAXY_STORE_PACKAGE = "com.sec.android.app.samsungapps"
    private const val AMAZON_APPSTORE_PACKAGE = "com.amazon.venezia"
    private const val AURORA_STORE_PACKAGE = "com.aurora.store"

    fun buildMarketUri(packageId: String = BuildConfig.APPLICATION_ID): String =
        "market://details?id=${Uri.encode(packageId)}"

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

    fun isPackageInstalled(context: Context, packageName: String): Boolean = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        true
    }.getOrDefault(false)

    fun openStoreUpdatePage(
        context: Context,
        preferApkpure: Boolean = false
    ): StoreLaunchOutcome {
        val packageId = BuildConfig.APPLICATION_ID
        val installerPackage = getInstallerPackageName(context)
        val hasApkpureApp = isPackageInstalled(context, APKPURE_PACKAGE)
        val hasPlayStore = isPackageInstalled(context, GOOGLE_PLAY_PACKAGE)

        val candidates = buildList {
            if (preferApkpure || installerPackage == APKPURE_PACKAGE) {
                if (hasApkpureApp) {
                    add(
                        Intent(Intent.ACTION_VIEW, buildMarketUri(packageId).toUri()).apply {
                            setPackage(APKPURE_PACKAGE)
                        } to "Opening update page in APKPure"
                    )
                }
                add(
                    Intent(Intent.ACTION_VIEW, buildApkpureWebUrl(packageId).toUri()) to
                        "Opening APKPure store listing"
                )
            } else {
                if (!installerPackage.isNullOrBlank()) {
                    add(
                        Intent(Intent.ACTION_VIEW, buildMarketUri(packageId).toUri()).apply {
                            setPackage(installerPackage)
                        } to "Opening update page in ${resolveInstallerLabel(installerPackage)}"
                    )
                }
                if (hasApkpureApp) {
                    add(
                        Intent(Intent.ACTION_VIEW, buildMarketUri(packageId).toUri()).apply {
                            setPackage(APKPURE_PACKAGE)
                        } to "Opening update page in APKPure"
                    )
                }
                if (hasPlayStore) {
                    add(
                        Intent(Intent.ACTION_VIEW, buildMarketUri(packageId).toUri()).apply {
                            setPackage(GOOGLE_PLAY_PACKAGE)
                        } to "Opening update page in Google Play"
                    )
                }
                add(
                    Intent(Intent.ACTION_VIEW, buildMarketUri(packageId).toUri()) to
                        "Opening installed app store"
                )
                add(
                    Intent(Intent.ACTION_VIEW, buildApkpureWebUrl(packageId).toUri()) to
                        "Opening APKPure web listing"
                )
            }
        }

        for ((intent, label) in candidates) {
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) {
                return StoreLaunchOutcome(opened = true, message = label)
            }
        }

        return StoreLaunchOutcome(
            opened = false,
            message = "No app store or browser found on this device"
        )
    }
}
