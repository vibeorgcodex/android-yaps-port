package org.vibeorg.yaps

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** Keeps the profile identity stable until all callbacks from the Activity have finished. */
internal class AppSession
    @JvmOverloads
    constructor(
        context: Context,
        reference: Boolean,
        regression: Boolean,
        newLaunch: Boolean = false,
    ) {
        private val appContext = context.applicationContext
        private val account =
            when {
                regression -> "regression_"
                reference -> "reference_"
                else -> ""
            }
        private val mode = context.getSharedPreferences(account + "app_mode", Context.MODE_PRIVATE)
        private val demoPreset = !regression && !reference && context.resources.getBoolean(R.bool.initial_demo_mode)
        private val generation: Long
        private val demo: Boolean

        init {
            val savedDemo = mode.getBoolean("demo", demoPreset)
            val savedGeneration = mode.getLong("generation", if (demoPreset) 1L else 0L)
            if (demoPreset && newLaunch && !savedDemo) {
                // A temporary exit can retire the previous demo profile and its downloads.
                generation = maxOf(savedGeneration, mode.getLong("retired", 0)) + 1
                demo = true
                mode
                    .edit()
                    .putLong("generation", generation)
                    .putBoolean("demo", true)
                    .apply()
            } else {
                generation = savedGeneration
                demo = savedDemo
            }
        }

        fun isDemo(): Boolean = demo

        fun isTemporaryStandardProfile(): Boolean = demoPreset && !demo

        fun identity(): String = if (demo) "${account}demo_${generation}_" else account

        fun name(base: String): String = identity() + base

        fun preferences(base: String): SharedPreferences = appContext.getSharedPreferences(name(base), Context.MODE_PRIVATE)

        fun switchMode(enabled: Boolean): Boolean {
            val edit = mode.edit().putBoolean("demo", enabled)
            if (enabled) {
                edit.putLong("generation", generation + 1)
            } else {
                edit.putLong("retired", generation)
            }
            return edit.commit()
        }

        fun pruneRetired() {
            val retired = mode.getLong("retired", 0)
            if (retired <= 0 || (demo && retired == generation)) return

            val prefix = "${account}demo_${retired}_"
            synchronized(Library.DOWNLOAD_LOCK) {
                val downloads = File(appContext.filesDir, prefix + "library-downloads")
                downloads.listFiles()?.forEach { if (!it.delete()) return }
                if (downloads.exists() && !downloads.delete()) return

                for (base in RETIRED_PREFERENCES) appContext.deleteSharedPreferences(prefix + base)
            }
            synchronized(AppSession::class.java) {
                if (mode.getLong("retired", 0) == retired) mode.edit().remove("retired").apply()
            }
        }

        private companion object {
            val RETIRED_PREFERENCES =
                listOf("library", "interface", "reader", "developer", "media_positions", "catalog_providers", "yaps.home")
        }
    }
