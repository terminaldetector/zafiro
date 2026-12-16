package com.niki914.zafiro.chat.agentic.device

import android.content.Intent
import com.niki914.logging.Logger
import com.niki914.xposed.api.util.ContextProvider
import com.niki914.zafiro.api.screen.AppHit
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.util.runCatchingCancellable
import kotlin.time.Duration.Companion.seconds

object AppLauncher {
    private const val LOG_TAG = "niki914_zafiro_AppLauncher"

    suspend fun launch(packageName: String?, appName: String?): ShowResult {
        val targetPackage = packageName?.takeIf { it.isNotBlank() }
        if (targetPackage != null) {
            return launchPackage(targetPackage)
        }
        val targetName = appName?.takeIf { it.isNotBlank() }
        if (targetName != null) {
            return launchByAppName(targetName)
        }
        return ShowResult.Failed("MISSING_REQUIRED_FIELD")
    }

    private suspend fun launchByAppName(appName: String): ShowResult {
        return when (val result = AppInfoProvider.cache().findByAppName(appName)) {
            is AppMatchResult.Found -> launchPackage(result.app.packageName)
            is AppMatchResult.Candidates -> ShowResult.Ambiguous(
                appName,
                result.apps.map { AppHit(it.packageName, it.appName) },
            )
            AppMatchResult.NotFound -> ShowResult.Failed("APP_NOT_FOUND")
        }
    }

    private suspend fun launchPackage(packageName: String): ShowResult {
        val context = ContextProvider.awaitOrNull(2.seconds)?.applicationContext
            ?: return ShowResult.Failed("CONTEXT_UNAVAILABLE")
        return runCatchingCancellable {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return ShowResult.Failed("NO_LAUNCHER_ACTIVITY")
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // WHY: Android can silently block a background launch, so only report the request.
            ShowResult.Shown("Launch requested. Verify the active window.")
        }.getOrElse { throwable ->
            Logger.w(LOG_TAG, "startActivity failed: ${throwable.message}")
            ShowResult.Failed("APP_LAUNCH_FAILED")
        }
    }
}
