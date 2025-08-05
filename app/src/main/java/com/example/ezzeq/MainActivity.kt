package com.example.ezzeq

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.delay
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

data class ParametricBand(
    val type: String,
    val freq: Float,
    val gain: Float,
    @SerializedName("Q")
    val q: Float
)

data class GraphicBand(
    val freq: Float,
    val gain: Float
)

data class FixedBand(
    val freq: Float,
    val gain: Float
)

data class EqProfile(
    var device: String = "",
    val type: String = "",
    @SerializedName("parametric")
    val parametric: List<ParametricBand> = emptyList(),
    @SerializedName("graphic")
    val graphic: List<GraphicBand> = emptyList(),
    @SerializedName("fixed_band")
    val fixedBand: List<FixedBand> = emptyList()
) {
    // FIX: Removed unused properties `graphicEqGains` and `fixedBandGains`.
    fun determineType(): String {
        val deviceLower = device.lowercase()
        return when {
            deviceLower.contains("iem") ||
                    deviceLower.contains("in-ear") ||
                    deviceLower.contains("earbud") -> "iem"
            deviceLower.contains("over-ear") ||
                    deviceLower.contains("headphone") ||
                    deviceLower.contains("hd") ||
                    deviceLower.contains("dt") ||
                    deviceLower.contains("he-") -> "over-ear"
            else -> "unknown"
        }
    }
}

data class AudioInfo(
    val sampleRate: String = "Unknown",
    val bitDepth: String = "Unknown",
    val channels: String = "Unknown",
    val qualityHint: String = "Standard",
    val isHighQualityOutput: Boolean = false
)

// FIX: The `context` property was unused and has been removed from the constructor.
class AudioEffectManager {
    private var equalizer: Equalizer? = null
    private var audioSessionId: Int = 0

    companion object {
        private const val TAG = "AudioEffectManager"
    }

    fun initializeEqualizer(sessionId: Int = 0): Boolean {
        return try {
            audioSessionId = sessionId
            equalizer?.release()
            equalizer = Equalizer(0, audioSessionId).apply {
                enabled = false
            }
            Log.d(TAG, "Equalizer initialized with ${equalizer?.numberOfBands} bands")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize equalizer", e)
            false
        }
    }

    fun enableEqualizer(enabled: Boolean) {
        try {
            equalizer?.enabled = enabled
            Log.d(TAG, "Equalizer " + if (enabled) "enabled" else "disabled")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to change equalizer state", e)
        }
    }

    fun applyEqProfile(profile: EqProfile) {
        val eq = equalizer ?: return
        try {
            when {
                profile.fixedBand.isNotEmpty() -> applyFixedBandEq(eq, profile.fixedBand)
                profile.graphic.isNotEmpty() -> applyGraphicEq(eq, profile.graphic)
                profile.parametric.isNotEmpty() -> applyParametricEq(eq, profile.parametric)
            }
            Log.d(TAG, "Applied EQ profile: ${profile.device}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply EQ profile", e)
        }
    }

    private fun applyFixedBandEq(eq: Equalizer, bands: List<FixedBand>) {
        val numBands = eq.numberOfBands.toInt()
        val bandLevelRange = eq.bandLevelRange
        for (i in 0 until numBands) {
            val centerFreq = eq.getCenterFreq(i.toShort()) / 1000f
            val closestBand = bands.minByOrNull { kotlin.math.abs(it.freq - centerFreq) }
            closestBand?.let { band ->
                val gainMillibels = (band.gain * 100).roundToInt()
                val clampedGain = gainMillibels.coerceIn(bandLevelRange[0].toInt(), bandLevelRange[1].toInt()).toShort()
                eq.setBandLevel(i.toShort(), clampedGain)
            }
        }
    }

    private fun applyGraphicEq(eq: Equalizer, bands: List<GraphicBand>) {
        val numBands = eq.numberOfBands.toInt()
        val bandLevelRange = eq.bandLevelRange
        for (i in 0 until numBands) {
            val centerFreq = eq.getCenterFreq(i.toShort()) / 1000f
            val closestBand = bands.minByOrNull { kotlin.math.abs(it.freq - centerFreq) }
            closestBand?.let { band ->
                val gainMillibels = (band.gain * 100).roundToInt()
                val clampedGain = gainMillibels.coerceIn(bandLevelRange[0].toInt(), bandLevelRange[1].toInt()).toShort()
                eq.setBandLevel(i.toShort(), clampedGain)
            }
        }
    }

    private fun applyParametricEq(eq: Equalizer, bands: List<ParametricBand>) {
        val numBands = eq.numberOfBands.toInt()
        val bandLevelRange = eq.bandLevelRange
        for (i in 0 until numBands) {
            val centerFreq = eq.getCenterFreq(i.toShort()) / 1000f
            var totalGain = 0f
            bands.forEach { band ->
                totalGain += calculateParametricGain(centerFreq, band)
            }
            val gainMillibels = (totalGain * 100).roundToInt()
            val clampedGain = gainMillibels.coerceIn(bandLevelRange[0].toInt(), bandLevelRange[1].toInt()).toShort()
            eq.setBandLevel(i.toShort(), clampedGain)
        }
    }

    private fun calculateParametricGain(freq: Float, band: ParametricBand): Float {
        if (band.freq <= 0f) return 0f
        val ratio = freq / band.freq

        return when (band.type.lowercase()) {
            "peaking" -> {
                val logRatio = ln(ratio.toDouble())
                val bandwidth = 1.0f / band.q
                val exponent = -0.5 * (logRatio / bandwidth).pow(2)
                // FIX: Cast result to Float to match the function's return type.
                // The calculation promotes to Double, causing a type mismatch.
                (band.gain * kotlin.math.exp(exponent)).toFloat()
            }
            "lowshelf" -> if (freq <= band.freq) band.gain else 0f
            "highshelf" -> if (freq >= band.freq) band.gain else 0f
            else -> 0f
        }
    }

    // FIX: Removed unused function `getEqualizerInfo`.

    fun release() {
        equalizer?.release()
        equalizer = null
    }
}

class AudioFormatDetector(private val context: Context) {
    fun getCurrentAudioInfo(): AudioInfo {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val sampleRateStr = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            val sampleRateInt = sampleRateStr?.toIntOrNull() ?: 0
            val isHighQuality = sampleRateInt > 48000
            val bitDepth = if (isHighQuality) "24-bit or higher" else "16-bit (Standard)"
            AudioInfo(
                sampleRate = if (sampleRateInt > 0) "$sampleRateInt Hz" else "Unknown",
                bitDepth = bitDepth,
                channels = "Stereo (Assumed)",
                qualityHint = if (isHighQuality) "High Quality" else "Standard",
                isHighQualityOutput = isHighQuality
            )
        } catch (e: Exception) {
            Log.e("AudioFormatDetector", "Error detecting audio format", e)
            AudioInfo()
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var audioEffectManager: AudioEffectManager
    private lateinit var audioFormatDetector: AudioFormatDetector

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            initializeAudioEffects()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FIX: Instantiation updated as AudioEffectManager no longer needs a context.
        audioEffectManager = AudioEffectManager()
        audioFormatDetector = AudioFormatDetector(this)
        checkPermissionsAndInitialize()
        val profiles = loadAllProfiles()

        setContent {
            MaterialTheme {
                EqApp(
                    profiles = profiles,
                    audioEffectManager = audioEffectManager,
                    audioFormatDetector = audioFormatDetector
                )
            }
        }
    }

    private fun checkPermissionsAndInitialize() {
        when {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.MODIFY_AUDIO_SETTINGS
            ) == PackageManager.PERMISSION_GRANTED -> {
                initializeAudioEffects()
            }
            else -> {
                requestPermissionLauncher.launch(Manifest.permission.MODIFY_AUDIO_SETTINGS)
            }
        }
    }

    private fun initializeAudioEffects() {
        audioEffectManager.initializeEqualizer(0)
    }

    private fun loadAllProfiles(): List<EqProfile> {
        val profiles = mutableListOf<EqProfile>()
        try {
            val fileList = assets.list("auto_eq") ?: emptyArray()
            fileList.filter { it.endsWith(".json") }.forEach { fileName ->
                loadEqProfileFromAssets(this, fileName)?.let { profiles.add(it) }
            }
            Log.d("EqLoader", "Loaded ${profiles.size} profiles successfully")
        } catch (e: Exception) {
            Log.e("EqLoader", "Error loading profiles", e)
        }
        return profiles.sortedBy { it.device }
    }

    private fun loadEqProfileFromAssets(context: Context, fileName: String): EqProfile? {
        return try {
            val jsonString = context.assets.open("auto_eq/$fileName").bufferedReader().use { it.readText() }
            val profile = Gson().fromJson<EqProfile>(jsonString, object : TypeToken<EqProfile>() {}.type)
            profile.device = fileName.removeSuffix(".json")
            profile
        } catch (e: Exception) {
            Log.w("EqLoader", "⚠️ Failed to load $fileName: ${e.message}")
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioEffectManager.release()
    }
}

@Composable
fun AudioInfoCard(audioInfo: AudioInfo, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (audioInfo.isHighQualityOutput)
                MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("🎵 Audio Output Info", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("Sample Rate:", style = MaterialTheme.typography.bodyMedium)
                Text(audioInfo.sampleRate, style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("Bit Depth:", style = MaterialTheme.typography.bodyMedium)
                Text(audioInfo.bitDepth, style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("Quality:", style = MaterialTheme.typography.bodyMedium)
                Text(
                    audioInfo.qualityHint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (audioInfo.isHighQualityOutput)
                        MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
            }
            if (audioInfo.isHighQualityOutput) {
                Text(
                    "✨ High-Quality Output Active",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
fun EqApp(
    profiles: List<EqProfile>,
    audioEffectManager: AudioEffectManager,
    audioFormatDetector: AudioFormatDetector
) {
    var currentAudioInfo by remember { mutableStateOf(AudioInfo()) }
    var selectedProfile by remember { mutableStateOf<EqProfile?>(null) }
    var isEqEnabled by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            currentAudioInfo = audioFormatDetector.getCurrentAudioInfo()
            delay(2000)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        AudioInfoCard(currentAudioInfo)
        Card {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("🎛️ Equalizer", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = isEqEnabled,
                        onCheckedChange = { enabled ->
                            isEqEnabled = enabled
                            audioEffectManager.enableEqualizer(enabled)
                            if (enabled && selectedProfile != null) {
                                audioEffectManager.applyEqProfile(selectedProfile!!)
                            }
                        }
                    )
                }
                selectedProfile?.let {
                    Text(
                        "Active Profile: ${it.device}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Button(
                        onClick = { audioEffectManager.applyEqProfile(it) },
                        enabled = isEqEnabled
                    ) {
                        Text("🔄 Reapply EQ")
                    }
                }
            }
        }
        AutoEqScreen(
            profiles = profiles,
            onProfileSelected = { profile ->
                selectedProfile = profile
                if (isEqEnabled) {
                    audioEffectManager.applyEqProfile(profile)
                }
            }
        )
    }
}

@Composable
fun EqCurveGraph(bands: List<GraphicBand>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxWidth().height(200.dp)) {
        if (bands.isEmpty()) return@Canvas
        val width = size.width
        val height = size.height
        val centerY = height / 2
        val minLogFreq = log10(bands.first().freq)
        val maxLogFreq = log10(bands.last().freq)
        val logFreqRange = maxLogFreq - minLogFreq
        val minGain = bands.minOfOrNull { it.gain } ?: -10f
        val maxGain = bands.maxOfOrNull { it.gain } ?: 10f
        val gainRange = maxOf(maxGain - minGain, 1f)
        val path = Path().apply {
            bands.forEachIndexed { i, band ->
                val logFreq = log10(band.freq)
                val x = if (logFreqRange > 0) ((logFreq - minLogFreq) / logFreqRange) * width else 0f
                val y = centerY - ((band.gain - minGain) / gainRange - 0.5f) * height * 0.8f
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        drawLine(Color.Gray, androidx.compose.ui.geometry.Offset(0f, centerY), androidx.compose.ui.geometry.Offset(width, centerY), 1f)
        drawPath(path, Color.Blue, style = Stroke(width = 3f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DropdownMenuBox(label: String, options: List<String>, selectedValue: String, onSelectionChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
        OutlinedTextField(
            value = selectedValue,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            // FIX: Use the non-deprecated overload for menuAnchor to resolve the warning.
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    onSelectionChange(option)
                    expanded = false
                })
            }
        }
    }
}

@Composable
fun AutoEqScreen(profiles: List<EqProfile>, onProfileSelected: (EqProfile) -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("all") }
    var selectedEqType by remember { mutableStateOf("graphic") }
    var index by remember { mutableStateOf(0) }

    val typeOptions = listOf("all", "iem", "over-ear", "unknown")
    val eqTypeOptions = listOf("graphic", "fixed_band", "parametric")

    val filteredProfiles = remember(query, selectedType, profiles) {
        profiles.filter {
            val profileType = it.determineType()
            it.device.contains(query, ignoreCase = true) && (selectedType == "all" || profileType == selectedType)
        }
    }

    val currentProfile = filteredProfiles.getOrNull(index)

    LaunchedEffect(filteredProfiles) {
        index = 0
    }

    LaunchedEffect(currentProfile) {
        currentProfile?.let { onProfileSelected(it) }
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search headphone model...") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DropdownMenuBox("Type", typeOptions, selectedType) { selectedType = it }
            DropdownMenuBox("EQ Type", eqTypeOptions, selectedEqType) { selectedEqType = it }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(currentProfile?.device ?: "No profile found", style = MaterialTheme.typography.headlineSmall)
                currentProfile?.let {
                    Text("Type: ${it.determineType()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (filteredProfiles.isNotEmpty()) {
                        Text("${index + 1} of ${filteredProfiles.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { if (filteredProfiles.isNotEmpty()) index = (index - 1 + filteredProfiles.size) % filteredProfiles.size },
                enabled = filteredProfiles.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) { Text("◀ Previous") }
            Button(
                onClick = { if (filteredProfiles.isNotEmpty()) index = (index + 1) % filteredProfiles.size },
                enabled = filteredProfiles.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) { Text("Next ▶") }
        }
        if (currentProfile != null) {
            when (selectedEqType) {
                "graphic" -> {
                    if (currentProfile.graphic.isNotEmpty()) {
                        Text("Graphic EQ Curve:", style = MaterialTheme.typography.titleMedium)
                        EqCurveGraph(currentProfile.graphic)
                    } else { Text("No graphic EQ data available") }
                }
                "fixed_band" -> {
                    if (currentProfile.fixedBand.isNotEmpty()) {
                        Text("Fixed Band EQ:", style = MaterialTheme.typography.titleMedium)
                        LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                            items(currentProfile.fixedBand) { band -> Text("${band.freq.toInt()} Hz: ${band.gain} dB") }
                        }
                    } else { Text("No fixed band EQ data available") }
                }
                "parametric" -> {
                    if (currentProfile.parametric.isNotEmpty()) {
                        Text("Parametric EQ:", style = MaterialTheme.typography.titleMedium)
                        LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                            items(currentProfile.parametric) { band -> Text("${band.type}: ${band.freq.toInt()} Hz, ${band.gain} dB, Q: ${band.q}") }
                        }
                    } else { Text("No parametric EQ data available") }
                }
            }
        }
    }
}