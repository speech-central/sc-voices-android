/*
 * Adreno System TTS integration.
 * SPDX-License-Identifier: GPL-3.0-or-later
 * See NOTICE for upstream copyright and attribution information.
 */
package com.labsii.voices

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.labsii.voices.runner.KokoroModelManager
import com.labsii.voices.runner.SpeechSample
import com.labsii.voices.runner.KokoroSelfTest
import com.labsii.voices.settings.AppSettings
import com.labsii.voices.settings.GeneratorSetting
import com.labsii.voices.runner.GeneratorProfile
import com.labsii.voices.runner.GeneratorSelection
import com.labsii.voices.runner.GeneratorTrial
import com.labsii.voices.runner.KokoroWorkerMode
import com.labsii.voices.runner.KokoroTestCapture
import com.labsii.voices.runner.KokoroRuntimeSelection
import com.labsii.voices.system.InstalledKokoroVoiceCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.Locale

/** First-run Kokoro installer and entry point to the installed system TTS engine. */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: KokoroModelManager
    private lateinit var settings: AppSettings

    private lateinit var downloadScreen: LinearLayout
    private lateinit var experienceScreen: LinearLayout
    private lateinit var readyScreen: LinearLayout
    private lateinit var downloadTitleView: TextView
    private lateinit var downloadDescriptionView: TextView
    private lateinit var statusView: TextView
    private lateinit var progressPercentView: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var retryButton: MaterialButton
    private var speechSample: SpeechSample? = null
    private lateinit var experienceCard: View
    private lateinit var experienceHeader: View
    private lateinit var readySampleView: TextView
    private lateinit var experienceTitleView: TextView
    private lateinit var experienceRows: LinearLayout
    private lateinit var experienceDetailView: TextView
    private lateinit var defaultVoiceView: TextView

    private var workerMode = KokoroWorkerMode.EXECUTABLE
    private var detectedRenderer: String? = null
    private var onboardingComplete = false
    private var selfTestPassed = false
    private var testingDevice = false
    private var meteredPromptShown = false
    private var meteredDialog: Dialog? = null
    private var diagnosticsButton: MaterialButton? = null
    private lateinit var alternativeEngineCard: MaterialCardView
    private var diagnosticText = ""
    private var generatorSetting = GeneratorSetting()
    private var savingMode = false
    private lateinit var failedTestCompatibility: MaterialCardView
    private val compatibilityViews = mutableListOf<Pair<TextView, MaterialButton>>()
    private val backgroundReadingCards = mutableListOf<Pair<TextView, MaterialButton>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = KokoroModelManager.get(applicationContext)
        settings = AppSettings(applicationContext)
        setSafeContent(buildUi())
        statusView.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        scope.launch {
            val saved = settings.snapshot()
            workerMode = saved.workerMode
            onboardingComplete = saved.onboardingComplete
            detectedRenderer = saved.testedRenderer
            generatorSetting = saved.generator
            refreshCompatibility()
            selfTestPassed = saved.testedGeneration == testGeneration() &&
                (saved.generator.force || saved.generator.autoVerified)
            speechSample = saved.sample.takeIf { selfTestPassed }
            launch {
                settings.snapshots.collect { snapshot ->
                    generatorSetting = snapshot.generator
                    refreshCompatibility()
                    if (selfTestPassed) {
                        speechSample = snapshot.sample
                        renderDeviceExperience(detectedRenderer)
                    }
                }
            }
            launch { manager.state.collect { renderState(it) } }
            manager.ensureInstalled()
        }
    }

    private var readingDialog: Dialog? = null
    private var resumed = false

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onPostResume() {
        super.onPostResume()
        resumed = true
        offerBackgroundReading()
        refreshBackgroundReading()
        refreshDefaultVoice()
    }

    override fun onDestroy() {
        meteredDialog?.dismiss()
        scope.cancel()
        readingDialog?.dismiss()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }

        content.addView(TextView(this).apply {
            text = getString(R.string.product_name)
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = getString(R.string.tagline)
            textSize = 16f
            setPadding(0, dp(8), 0, dp(24))
        })

        downloadScreen = buildDownloadScreen()
        experienceScreen = buildExperienceScreen()
        readyScreen = buildReadyScreen()
        content.addView(downloadScreen, matchParams())
        content.addView(experienceScreen, matchParams())
        content.addView(readyScreen, matchParams())
        showScreen(downloadScreen)

        return ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
    }

    private fun buildDownloadScreen(): LinearLayout = screen().apply {
        addView(card(matchParams()) { cardContent ->
            downloadTitleView = sectionTitle(getString(R.string.download_title))
            cardContent.addView(downloadTitleView)
            downloadDescriptionView = bodyText(
                getString(R.string.download_intro),
            )
            cardContent.addView(downloadDescriptionView)
            progressBar = LinearProgressIndicator(this@MainActivity).apply {
                max = 100
                progress = 0
                isIndeterminate = true
            }
            cardContent.addView(progressBar, matchParams(top = 20))
            val progressTextRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(0, dp(14), 0, 0)
            }
            statusView = bodyText(getString(R.string.checking)).apply {
                setPadding(0, 0, dp(12), 0)
            }
            progressTextRow.addView(statusView, weightedParams())
            progressPercentView = bodyText("").apply {
                setPadding(0, 0, 0, 0)
                gravity = Gravity.END
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
            }
            progressTextRow.addView(
                progressPercentView,
                LinearLayout.LayoutParams(
                    maxOf(dp(56), kotlin.math.ceil(progressPercentView.paint.measureText(formatPercent(100))).toInt()),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            cardContent.addView(progressTextRow, matchParams())
            retryButton = outlinedButton(getString(R.string.retry_download)).apply {
                visibility = View.GONE
                setOnClickListener { manager.retry() }
            }
            cardContent.addView(retryButton, matchParams(top = 20))
            if (BuildConfig.DEBUG) {
                val copy = diagnosticsButton().apply { visibility = View.GONE }
                diagnosticsButton = copy
                cardContent.addView(copy, matchParams(top = 12))
            }
        })
        alternativeEngineCard = card { cardContent ->
            cardContent.addView(sectionTitle(getString(R.string.alternative_title)))
            cardContent.addView(bodyText(
                getString(R.string.alternative_body),
            ))
            cardContent.addView(primaryButton(getString(R.string.alternative_link)).apply {
                setOnClickListener { openAlternativeEngine() }
            }, matchParams(top = 20))
        }.apply { visibility = View.GONE }
        failedTestCompatibility = compatibilityCard().apply { visibility = View.GONE }
        addView(failedTestCompatibility, matchParams(top = 16))
        addView(alternativeEngineCard, matchParams(top = 16))
    }

    private fun buildExperienceScreen(): LinearLayout = screen().apply {
        experienceCard = card(matchParams()) { cardContent ->
            experienceTitleView = sectionTitle(getString(R.string.checking_experience))
            cardContent.addView(experienceTitleView)
            experienceHeader = ratingHeader()
            cardContent.addView(experienceHeader, matchParams(top = 16))
            experienceRows = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            cardContent.addView(experienceRows, matchParams())
            experienceDetailView = bodyText("").apply { visibility = View.GONE }
            cardContent.addView(experienceDetailView, matchParams(top = 12))
        }
        addView(experienceCard)

        addView(compatibilityCard(), matchParams(top = 16))
        addView(backgroundReadingCard(), matchParams(top = 16))
        addView(speechCentralCard(), matchParams(top = 16))
        addView(primaryButton(getString(R.string.next)).apply {
            setOnClickListener {
                onboardingComplete = true
                scope.launch { settings.completeOnboarding() }
                showScreen(readyScreen)
            }
        }, matchParams(top = 24))
    }

    private fun buildReadyScreen(): LinearLayout = screen().apply {
        addView(card(matchParams()) { cardContent ->
            cardContent.addView(sectionTitle(getString(R.string.ready)))
            cardContent.addView(bodyText(
                getString(R.string.ready_body),
            ))
            readySampleView = bodyText("").apply { visibility = View.GONE }
            cardContent.addView(readySampleView, matchParams(top = 12))
        })
        addView(defaultVoiceCard(), matchParams(top = 16))
        addView(compatibilityCard(), matchParams(top = 16))
        addView(backgroundReadingCard(), matchParams(top = 16))
        addView(speechCentralCard(), matchParams(top = 16))
        if (BuildConfig.DEBUG) addView(diagnosticsButton(), matchParams(top = 16))
        addView(outlinedButton(getString(R.string.credits)).apply {
            setOnClickListener { startActivity(Intent(this@MainActivity, CreditsActivity::class.java)) }
        }, matchParams(top = 24))
    }

    private fun speechCentralCard(): MaterialCardView = card { cardContent ->
        cardContent.addView(sectionTitle(getString(R.string.reading_title)))
        for (id in listOf(R.string.reading_buffer, R.string.reading_energy, R.string.reading_narration, R.string.reading_funding)) {
            val benefit = android.text.SpannableString(getString(id))
            benefit.setSpan(android.text.style.BulletSpan(dp(10)), 0, benefit.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            cardContent.addView(bodyText("").apply { text = benefit })
        }
        cardContent.addView(bodyText(getString(R.string.reading_note)).apply { textSize = 13f },
            matchParams(top = 4))
        cardContent.addView(primaryButton(getString(R.string.get_sc)).apply {
            setOnClickListener { openSpeechCentral() }
        }, matchParams(top = 20))
    }

    private fun defaultVoiceCard(): MaterialCardView = card { content ->
        content.addView(sectionTitle(getString(R.string.default_voice)))
        defaultVoiceView = bodyText(getString(R.string.voice_locale, "Heart", Locale.US.getDisplayName(resources.configuration.locales[0]))).apply {
            setTypeface(typeface, Typeface.BOLD)
        }
        content.addView(defaultVoiceView)
        content.addView(primaryButton(getString(R.string.choose_voice)).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, VoiceSettingsActivity::class.java))
            }
        }, matchParams(top = 16))
    }

    private fun refreshDefaultVoice() {
        if (!::defaultVoiceView.isInitialized) return
        scope.launch {
            val selected = settings.snapshot().defaultVoiceId
            val voice = InstalledKokoroVoiceCatalog(applicationContext).findByVoiceName(selected) ?: InstalledKokoroVoiceCatalog(applicationContext).preferred()
            defaultVoiceView.text = if (voice == null) {
                getString(R.string.voice_locale, "Heart", Locale.US.getDisplayName(resources.configuration.locales[0]))
            } else {
                getString(R.string.voice_locale, voice.displayName.removePrefix("Kokoro "), voice.locale.getDisplayName(resources.configuration.locales[0]))
            }
        }
    }

    private fun compatibilityCard(): MaterialCardView = card { content ->
        content.addView(sectionTitle(getString(R.string.compat_title)))
        content.addView(bodyText(getString(R.string.compat_body)), matchParams(top = 8))
        val status = bodyText("")
        val change = outlinedButton(getString(R.string.compat_change)).apply {
            setOnClickListener { chooseCompatibility() }
        }
        content.addView(status, matchParams(top = 12))
        content.addView(change, matchParams(top = 12))
        compatibilityViews.add(status to change)
        refreshCompatibility()
    }

    private fun refreshCompatibility() {
        val status = when {
            generatorSetting.force -> R.string.compat_forced
            !generatorSetting.autoVerified -> R.string.compat_auto_pending
            generatorSetting.automatic == GeneratorProfile.COMPATIBLE -> R.string.compat_auto_active
            else -> R.string.compat_auto_standard
        }
        for ((label, change) in compatibilityViews) {
            label.setText(status)
            change.isEnabled = !savingMode && !testingDevice
        }
    }

    private fun chooseCompatibility() {
        if (savingMode || testingDevice) return
        val choices = arrayOf(getString(R.string.compat_auto), getString(R.string.compat_use))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.compat_title)
            .setSingleChoiceItems(choices, if (generatorSetting.force) 1 else 0) { dialog, index ->
                dialog.dismiss()
                val force = index == 1
                if (force != generatorSetting.force) scope.launch {
                    savingMode = true
                    refreshCompatibility()
                    try {
                        settings.forceCompatibility(force)
                        val saved = settings.snapshot()
                        generatorSetting = saved.generator
                        speechSample = saved.sample
                        if (!force && !saved.generator.autoVerified) selfTestPassed = false
                        if (!selfTestPassed && manager.state.value is KokoroModelManager.State.Ready) {
                            renderState(KokoroModelManager.State.Ready)
                        } else if (selfTestPassed) renderDeviceExperience(detectedRenderer)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, R.string.compat_save_error, Toast.LENGTH_LONG).show()
                    } finally {
                        savingMode = false
                        refreshCompatibility()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun diagnosticsButton(): MaterialButton = outlinedButton(getString(R.string.copy_diagnostics)).apply {
        setOnClickListener {
            val report = buildString {
                appendLine("SC Kokoro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("Device: ${Build.MODEL}; build: ${Build.FINGERPRINT}")
                appendLine("Saved runtime: ${workerMode.id}; generator: ${generatorSetting.effective.id}; forced: ${generatorSetting.force}")
                detectedRenderer?.let { appendLine("Renderer: $it") }
                if (diagnosticText.isNotBlank()) append(diagnosticText)
            }
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                ClipData.newPlainText(getString(R.string.clipboard_label), report))
            Toast.makeText(this@MainActivity, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun runGeneratorTrial(mode: KokoroWorkerMode, profile: GeneratorProfile): GeneratorTrial {
        statusView.setText(when {
            profile == GeneratorProfile.COMPATIBLE -> R.string.compat_testing
            mode == KokoroWorkerMode.EXECUTABLE -> R.string.test_standard
            else -> R.string.test_service
        })
        val capture = KokoroTestCapture.begin(mode, profile)
        try {
            var failure: Exception? = null
            var sample: SpeechSample? = null
            try {
                sample = KokoroSelfTest.run(applicationContext, capture)
            } catch (problem: Exception) {
                if (problem is CancellationException && problem !is TimeoutCancellationException) throw problem
                failure = problem
            }
            val safe = capture.entered && capture.finished.isCompleted &&
                failure !is KokoroSelfTest.Interrupted && failure !is TimeoutCancellationException
            val signature = capture.probe.signature()
            val report = if (!BuildConfig.DEBUG) "" else "Generator: ${profile.id}; real synthesizeToFile: ${failure?.toString() ?: "PASS (non-silent PCM)"}\n" +
                "Own service entered: ${capture.entered}; retired: ${capture.finished.isCompleted}; generator failure before PCM: ${capture.generatorFailureBeforePcm}; numerical failure before PCM: ${capture.nonFiniteBeforePcm}\n" +
                "Fixture: ${signature ?: "unavailable"}; audioMs=${sample?.audioMs}; generationMs=${sample?.elapsedMs}\n" +
                capture.report()
            return GeneratorTrial(profile, failure == null, safe, capture.nonFiniteBeforePcm,
                signature, sample, capture.renderer, report, capture.generatorFailureBeforePcm)
        } finally { KokoroTestCapture.end(capture) }
    }

    private fun backgroundReadingCard(): MaterialCardView = card { content ->
        content.addView(sectionTitle(getString(R.string.background_reading_title)))
        content.addView(bodyText(getString(R.string.background_reading_explanation)))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val status = bodyText("").apply {
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, dp(12), 0)
        }
        val button = primaryButton(getString(R.string.background_reading_edit)).apply {
            setOnClickListener { showReadingExplanation() }
        }
        row.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        content.addView(row, matchParams(top = 12))
        backgroundReadingCards.add(status to button)
    }

    private fun batteryExempt(): Boolean? = runCatching {
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName)
    }.getOrNull()

    private fun refreshBackgroundReading() {
        val exempt = batteryExempt()
        for ((status, _) in backgroundReadingCards) {
            status.setText(when (exempt) {
                true -> R.string.background_reading_enabled
                false -> R.string.background_reading_disabled
                null -> R.string.background_reading_unknown
            })
        }
    }

    private fun offerBackgroundReading() {
        if (!resumed || !selfTestPassed || downloadScreen.visibility == View.VISIBLE ||
            isFinishing || isDestroyed || readingDialog?.isShowing == true) return
        if (getPreferences(MODE_PRIVATE).getBoolean("readingPromptHandled", false)) return
        val restricted = runCatching {
            getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted
        }.getOrNull() == true
        val targeted = listOf(Build.MANUFACTURER, Build.BRAND).any {
            it.trim().lowercase(Locale.ROOT) in setOf("samsung", "xiaomi", "redmi", "poco")
        }
        if (batteryExempt() == false && (restricted || targeted)) showReadingExplanation()
    }

    private fun showReadingExplanation() {
        if (isFinishing || isDestroyed || readingDialog?.isShowing == true) return
        val exempt = batteryExempt() == true
        fun handled() {
            getPreferences(MODE_PRIVATE).edit().putBoolean("readingPromptHandled", true).apply()
        }
        val message = if (exempt) getString(R.string.background_reading_enabled)
            else getString(R.string.reading_prompt_body) + "\n\n" +
                getString(R.string.background_reading_manual).replace("SC Kokoro", getString(R.string.app_name))
        readingDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.background_reading_title)
            .setMessage(message)
            .setNegativeButton(if (exempt) android.R.string.cancel else R.string.reading_later) { _, _ ->
                handled()
            }
            .setPositiveButton(R.string.reading_settings) { _, _ ->
                handled()
                openBackgroundReadingSettings()
            }
            .setOnCancelListener { handled() }
            .show()
    }

    private fun openBackgroundReadingSettings() {
        // No direct exemption request or automatic navigation. The user chooses
        // the app in Settings; refresh on return checks the actual OS state.
        val intents = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                Toast.makeText(this, R.string.background_reading_manual, Toast.LENGTH_LONG).show()
                return
            } catch (_: ActivityNotFoundException) {
                // Fall back to app details when the battery list is unavailable.
            } catch (_: SecurityException) {
                // Managed devices may block a settings screen.
            }
        }
        Toast.makeText(this, R.string.background_reading_unavailable, Toast.LENGTH_LONG).show()
    }

    private fun renderDeviceExperience(renderer: String?) {
        val legacyProfile = when {
            renderer?.contains("Adreno", ignoreCase = true) == true && renderer.contains("619") ->
                DeviceExperience(getString(R.string.experience_for, renderer), listOf(
                    Rating(getString(R.string.linear), 6.5),
                    Rating(getString(R.string.nonlinear), 4.5),
                    Rating(getString(R.string.accessibility), 1.5),
                ))
            renderer?.contains("Adreno", ignoreCase = true) == true && renderer.contains("620") ->
                DeviceExperience(getString(R.string.experience_for, renderer), listOf(
                    Rating(getString(R.string.linear), 9.0),
                    Rating(getString(R.string.nonlinear), 6.5),
                    Rating(getString(R.string.accessibility), 2.5),
                ))
            renderer?.contains("Adreno", ignoreCase = true) == true && listOf(" 730", " 740", " 750", " 830").any(renderer::contains) ->
                DeviceExperience(getString(R.string.experience_for, renderer), listOf(
                    Rating(getString(R.string.linear), 10.0),
                    Rating(getString(R.string.nonlinear), 7.5),
                    Rating(getString(R.string.accessibility), 3.5),
                ), getString(R.string.rating_note))
            else -> null
        }

        // The A57 reference generated 2.95 s of audio in ~2.07 s once initialized.
        val reference = if (generatorSetting.effective == GeneratorProfile.STANDARD && Build.MODEL == "SM-A576B" &&
            renderer?.contains("Xclipse 550", ignoreCase = true) == true
        ) SpeechSample(2950, 2070) else null
        val measured = (speechSample ?: reference)?.readingEstimateRes()?.let { getString(it) }
        val profile = if (measured == null && generatorSetting.effective == GeneratorProfile.STANDARD) legacyProfile else null
        readySampleView.text = measured
        readySampleView.visibility = if (measured == null) View.GONE else View.VISIBLE
        experienceCard.visibility = if (profile == null && measured == null) View.GONE else View.VISIBLE
        experienceHeader.visibility = if (profile == null) View.GONE else View.VISIBLE
        experienceRows.visibility = experienceHeader.visibility
        experienceTitleView.text = profile?.title ?: getString(R.string.expected)
        experienceRows.removeAllViews()
        profile?.ratings?.forEach { experienceRows.addView(ratingRow(it), matchParams(top = 12)) }
        val detail = listOfNotNull(profile?.detail?.takeIf { it.isNotBlank() }, measured).joinToString("\n\n")
        experienceDetailView.text = detail
        experienceDetailView.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun ratingHeader(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@MainActivity).apply {
            text = getString(R.string.use_case)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }, weightedParams())
        addView(TextView(this@MainActivity).apply {
            text = getString(R.string.rating)
            textSize = 12f
            gravity = Gravity.START
            setTypeface(typeface, Typeface.BOLD)
        }, weightedParams())
    }

    private fun ratingRow(rating: Rating): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = rating.label
            textSize = 15f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(12), 0)
        }, weightedParams())
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.rating_value, java.text.NumberFormat.getNumberInstance(resources.configuration.locales[0]).format(rating.value))
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(LinearProgressIndicator(this@MainActivity).apply {
                max = 100
                progress = (rating.value * 10).toInt()
            }, matchParams(top = 6))
        }, weightedParams())
    }

    private suspend fun renderState(state: KokoroModelManager.State) {
        if (state !is KokoroModelManager.State.WaitingForMeteredApproval) {
            meteredDialog?.dismiss()
            meteredDialog = null
        }
        diagnosticsButton?.visibility = View.GONE
        alternativeEngineCard.visibility = View.GONE
        failedTestCompatibility.visibility = View.GONE
        when (state) {
            KokoroModelManager.State.NotInstalled, KokoroModelManager.State.Preparing -> {
                meteredPromptShown = false
                showScreen(downloadScreen)
                downloadTitleView.text = getString(R.string.download_title)
                progressBar.visibility = View.VISIBLE
                progressBar.isIndeterminate = true
                retryButton.visibility = View.GONE
                statusView.text = getString(R.string.preparing)
                progressPercentView.text = ""
            }
            is KokoroModelManager.State.Downloading -> {
                showScreen(downloadScreen)
                downloadTitleView.text = getString(R.string.download_title)
                progressBar.visibility = View.VISIBLE
                progressBar.isIndeterminate = false
                progressBar.progress = state.progress
                retryButton.visibility = View.GONE
                statusView.text = "${state.currentFile}\n" +
                    getString(R.string.progress_bytes, formatBytes(state.bytesDone), formatBytes(state.bytesTotal))
                progressPercentView.text = formatPercent(state.progress)
            }
            KokoroModelManager.State.WaitingForNetwork -> {
                showDownloadAction(
                    getString(R.string.offline),
                    getString(R.string.offline_body),
                    getString(R.string.retry_download),
                ) { manager.retry() }
            }
            is KokoroModelManager.State.WaitingForMeteredApproval -> {
                showDownloadAction(
                    getString(R.string.metered_title),
                    getString(R.string.metered_body, formatBytes(state.remainingBytes)),
                    getString(R.string.download),
                ) { confirmMeteredDownload(state.remainingBytes) }
                if (!meteredPromptShown) confirmMeteredDownload(state.remainingBytes)
            }
            KokoroModelManager.State.Ready -> {
                val installed = InstalledKokoroVoiceCatalog(applicationContext).installed()
                installed.firstOrNull()?.let { first ->
                    val locales = android.content.res.Resources.getSystem().configuration.locales
                    val preferredLocale = (0 until locales.size()).map { locales[it] }.firstOrNull { loc -> installed.any { it.locale.language == loc.language } }
                    val initial = if (onboardingComplete || preferredLocale == null) first else
                        installed.firstOrNull { it.id == "bf_emma" && preferredLocale.language == "en" && preferredLocale.country == "GB" }
                        ?: installed.firstOrNull { it.locale.language == preferredLocale.language } ?: first
                    settings.initializeDefaultVoice(initial.id)
                }
                refreshDefaultVoice()
                if (!selfTestPassed) {
                    if (testingDevice) return
                    testingDevice = true
                    showScreen(downloadScreen)
                    downloadTitleView.text = getString(R.string.testing)
                    downloadDescriptionView.text = getString(R.string.test_intro)
                    statusView.text = getString(R.string.test_silent)
                    progressPercentView.text = ""
                    progressBar.visibility = View.VISIBLE
                    progressBar.isIndeterminate = true
                    retryButton.visibility = View.GONE
                    try {
                        val force = settings.snapshot().generator.force
                        val attempts = KokoroRuntimeSelection.test(true, workerMode) { mode ->
                            val result = GeneratorSelection.forHost(force) { runGeneratorTrial(mode, it) }
                            val chosen = result.selected
                            val last = result.trials.last()
                            KokoroRuntimeSelection.Attempt(mode, chosen != null, last.canContinue,
                                chosen?.renderer ?: last.renderer,
                                if (!BuildConfig.DEBUG) "" else "Runtime: ${mode.id}; generator decision: ${result.reason}\n" +
                                    result.trials.joinToString("\n") { it.report }, chosen?.sample, result)
                        }
                        val passed = attempts.lastOrNull { it.passed }
                        if (BuildConfig.DEBUG) diagnosticText = listOf(
                            "SC Kokoro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            "Device: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}",
                            "Build: ${Build.FINGERPRINT}",
                            "Selection: automatic; NDK: 30.0.16248370",
                            "Successful runtime: ${passed?.mode?.id ?: "none"}",
                            "Native implementation: modified adreno-llms; upstream fault not established.",
                            attempts.joinToString("\n\n--- Next attempt ---\n\n") { it.report },
                        ).joinToString("\n")
                        if (passed == null) {
                            showDownloadAction(getString(R.string.test_failed),
                                listOf(
                                    getString(if (attempts.size == 2) R.string.test_both_failed else R.string.test_not_confirmed),
                                    getString(R.string.test_retry_body),
                                ).joinToString("\n\n"),
                                getString(R.string.retry_test)) { scope.launch { renderState(KokoroModelManager.State.Ready) } }
                            diagnosticsButton?.visibility = View.VISIBLE
                            alternativeEngineCard.visibility = View.VISIBLE
                            failedTestCompatibility.visibility = View.VISIBLE
                            return
                        }
                        val generation = testGeneration(passed.mode)
                        settings.saveDeviceTest(generation, passed.renderer, passed.mode, checkNotNull(passed.generator))
                        val updated = settings.snapshot()
                        generatorSetting = updated.generator
                        speechSample = updated.sample
                        refreshCompatibility()
                        workerMode = passed.mode
                        detectedRenderer = passed.renderer
                        selfTestPassed = true
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        if (BuildConfig.DEBUG) diagnosticText += "\nSelection could not be completed: $failure"
                        showDownloadAction(getString(R.string.save_failed), getString(R.string.save_retry),
                            getString(R.string.retry_test)) { scope.launch { renderState(KokoroModelManager.State.Ready) } }
                        diagnosticsButton?.visibility = View.VISIBLE
                        return
                    } finally {
                        testingDevice = false
                        refreshCompatibility()
                    }
                }
                showScreen(if (onboardingComplete) readyScreen else experienceScreen)
                renderDeviceExperience(detectedRenderer)
            }
            is KokoroModelManager.State.Failed -> {
                showDownloadAction(getString(R.string.download_failed), state.message, getString(R.string.retry_download)) { manager.retry() }
            }
        }
    }

    private fun showDownloadAction(title: String, message: String, action: String, onClick: () -> Unit) {
        showScreen(downloadScreen)
        downloadTitleView.text = title
        progressBar.isIndeterminate = false
        progressBar.visibility = View.GONE
        progressPercentView.text = ""
        statusView.text = message
        retryButton.text = action
        retryButton.visibility = View.VISIBLE
        retryButton.setOnClickListener { onClick() }
    }

    private fun confirmMeteredDownload(remainingBytes: Long) {
        if (meteredDialog?.isShowing == true || isFinishing || isDestroyed) return
        meteredPromptShown = true
        meteredDialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.confirm_metered))
            .setMessage(
                getString(R.string.confirm_body, formatBytes(remainingBytes)),
            )
            .setPositiveButton(getString(R.string.download)) { _, _ -> manager.retry(allowMetered = true) }
            .setNegativeButton(getString(R.string.not_now), null)
            .show()
    }

    private fun showScreen(screen: View) {
        downloadScreen.visibility = if (screen === downloadScreen) View.VISIBLE else View.GONE
        experienceScreen.visibility = if (screen === experienceScreen) View.VISIBLE else View.GONE
        readyScreen.visibility = if (screen === readyScreen) View.VISIBLE else View.GONE
        refreshBackgroundReading()
        offerBackgroundReading()
    }

    private fun testGeneration(mode: KokoroWorkerMode = workerMode): String =
        "auto:${mode.id}:${BuildConfig.VERSION_NAME}:${packageManager.getPackageInfo(packageName, 0).lastUpdateTime}:${Build.FINGERPRINT}"

    private fun openSpeechCentral() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SPEECH_CENTRAL_URL)))
    }

    private fun openAlternativeEngine() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ALTERNATIVE_ENGINE_URL)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.no_play), Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, getString(R.string.play_unavailable), Toast.LENGTH_LONG).show()
        }
    }

    private fun screen(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    private fun card(
        params: LinearLayout.LayoutParams? = null,
        content: (LinearLayout) -> Unit,
    ): MaterialCardView = MaterialCardView(this).apply {
        val cardContent = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        content(cardContent)
        addView(cardContent)
        if (params != null) layoutParams = params
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 21f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setPadding(0, dp(8), 0, 0)
    }

    private fun primaryButton(text: String): MaterialButton = MaterialButton(this).apply {
        this.text = text
    }

    private fun outlinedButton(text: String): MaterialButton = MaterialButton(
        this,
        null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle,
    ).apply {
        this.text = text
    }

    private fun matchParams(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
        }

    private fun weightedParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    private fun formatPercent(progress: Int): String =
        java.text.NumberFormat.getPercentInstance(resources.configuration.locales[0]).format(progress / 100.0)

    private fun formatBytes(bytes: Long): String =
        getString(R.string.size_mb, bytes / 1_000_000.0)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class Rating(val label: String, val value: Double)
    private data class DeviceExperience(
        val title: String,
        val ratings: List<Rating>,
        val detail: String = "",
    )


    private companion object {
        const val SPEECH_CENTRAL_URL =
            "https://play.google.com/store/apps/details?id=com.labsiisoftware.speechcentral"
        const val ALTERNATIVE_ENGINE_URL =
            "https://play.google.com/store/apps/details?id=ai.lookbe.tts"
    }
}
