package com.lx.simplewatermarkcamera.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.originalTarget
import com.lx.simplewatermarkcamera.data.watermarkedTarget
import com.lx.simplewatermarkcamera.domain.FontSizeLevel
import com.lx.simplewatermarkcamera.domain.LogoColorOption
import com.lx.simplewatermarkcamera.domain.LogoPosition
import com.lx.simplewatermarkcamera.domain.LogoSource
import com.lx.simplewatermarkcamera.domain.OpacityLevel
import com.lx.simplewatermarkcamera.domain.StorageMode
import com.lx.simplewatermarkcamera.domain.WatermarkConfig

private data class WatermarkTemplate(
    val name: String,
    val applyTo: (WatermarkConfig) -> WatermarkConfig,
)

private val builtInTemplates = listOf(
    WatermarkTemplate("工程巡检") { current ->
        current.copy(
            title = "工程巡检",
            showTime = true,
            showCoordinates = true,
            showAltitude = false,
            showHeading = true,
            showAddress = false,
            showWeather = false,
            showLogo = true,
        )
    },
    WatermarkTemplate("室外勘察") { current ->
        current.copy(
            title = "室外勘察",
            showTime = true,
            showCoordinates = true,
            showAltitude = true,
            showHeading = true,
            showAddress = true,
            showWeather = true,
            showLogo = true,
        )
    },
    WatermarkTemplate("仅时间") { current ->
        current.copy(
            title = "",
            showTime = true,
            showCoordinates = false,
            showAltitude = false,
            showHeading = false,
            showAddress = false,
            showWeather = false,
            showLogo = false,
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    config: WatermarkConfig,
    onBack: () -> Unit,
    onUpdateConfig: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
    onLogoPicked: (Uri) -> Unit,
    onStorageFolderPicked: (isWatermarked: Boolean, treeUri: Uri) -> Unit,
) {
    val context = LocalContext.current
    val storageRepo = remember(context) { PhotoStorageRepository(context) }
    var title by remember(config.title) { mutableStateOf(config.title) }
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(onLogoPicked)
    }
    val pickWatermarkedDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { onStorageFolderPicked(true, it) }
    }
    val pickOriginalDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { onStorageFolderPicked(false, it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("水印与存储设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TemplateAndCaptureSection(
                config = config,
                title = title,
                onTitleChanged = { newTitle ->
                    title = newTitle
                    onUpdateConfig { it.copy(title = newTitle) }
                },
                onTemplateApplied = { template ->
                    val updated = template.applyTo(config)
                    title = updated.title
                    onUpdateConfig(template.applyTo)
                },
                onUpdateConfig = onUpdateConfig,
            )

            HorizontalDivider()

            StoragePathsSection(
                config = config,
                watermarkedPathSummary = remember(config.watermarkedStorageMode, config.watermarkedCustomTreeUri, config.watermarkedPublicRelativePath) {
                    storageRepo.describeTarget(config.watermarkedTarget())
                },
                originalPathSummary = remember(config.originalStorageMode, config.originalCustomTreeUri, config.originalPublicRelativePath) {
                    storageRepo.describeTarget(config.originalTarget())
                },
                onPickWatermarkedFolder = {
                    val initial = config.watermarkedCustomTreeUri?.let(Uri::parse)
                    pickWatermarkedDir.launch(initial)
                },
                onPickOriginalFolder = {
                    val initial = config.originalCustomTreeUri?.let(Uri::parse)
                    pickOriginalDir.launch(initial)
                },
                onUpdateConfig = onUpdateConfig,
            )

            HorizontalDivider()

            LogoSection(
                config = config,
                onPickLogo = {
                    pickLogo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onUpdateConfig = onUpdateConfig,
            )

            HorizontalDivider()

            FieldsAndOpacitySection(config = config, onUpdateConfig = onUpdateConfig)
        }
    }
}

@Composable
private fun TemplateAndCaptureSection(
    config: WatermarkConfig,
    title: String,
    onTitleChanged: (String) -> Unit,
    onTemplateApplied: (WatermarkTemplate) -> Unit,
    onUpdateConfig: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
) {
    Text("快速模板", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        builtInTemplates.forEach { template ->
            OutlinedButton(
                onClick = { onTemplateApplied(template) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(template.name, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    HorizontalDivider()

    Text("拍照速度", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    SettingSwitch("极速快门与连拍优化", config.preferFastCapture) { v ->
        onUpdateConfig { it.copy(preferFastCapture = v) }
    }
    Text(
        "开启后按下快门零等待立即抓拍，定位/天气与水印合成在后台并行处理；关闭则优先传感器最高画质模式。",
        style = MaterialTheme.typography.bodySmall,
    )

    HorizontalDivider()

    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = title,
        onValueChange = onTitleChanged,
        label = { Text("自定义标题") },
        singleLine = true,
    )

    Text("字体大小", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FontSizeLevel.entries.forEach { level ->
            SelectableOptionButton(
                label = level.label,
                selected = config.fontSizeLevel == level,
                onClick = { onUpdateConfig { it.copy(fontSizeLevel = level) } },
            )
        }
    }
}

@Composable
private fun StoragePathsSection(
    config: WatermarkConfig,
    watermarkedPathSummary: String,
    originalPathSummary: String,
    onPickWatermarkedFolder: () -> Unit,
    onPickOriginalFolder: () -> Unit,
    onUpdateConfig: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
) {
    Text("存储与保存路径（可分别指定）", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)

    SingleTargetStorageCard(
        heading = "带水印照片保存路径",
        currentSummary = watermarkedPathSummary,
        mode = config.watermarkedStorageMode,
        publicRelativePath = config.watermarkedPublicRelativePath,
        defaultPublicHint = WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH,
        onSelectMode = { mode ->
            if (mode == StorageMode.CustomFolder && config.watermarkedCustomTreeUri.isNullOrBlank()) {
                onPickWatermarkedFolder()
            } else {
                onUpdateConfig { it.copy(watermarkedStorageMode = mode) }
            }
        },
        onPublicPathChanged = { path -> onUpdateConfig { it.copy(watermarkedPublicRelativePath = path) } },
        onPickCustomFolder = onPickWatermarkedFolder,
    )

    SettingSwitch("同时保存无水印原图", config.saveOriginal) { v ->
        onUpdateConfig { it.copy(saveOriginal = v) }
    }
    Text(
        if (config.saveOriginal) {
            "已开启：编辑本软件拍出的照片时，支持随时去除水印或重新编辑水印内容。"
        } else {
            "已关闭：将不保存无水印原图，拍出的照片后续无法无损去除或重新编辑水印。"
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (config.saveOriginal) Color(0xFFB7C8BF) else Color(0xFFFFB74D),
    )

    if (config.saveOriginal) {
        SingleTargetStorageCard(
            heading = "无水印原图保存路径",
            currentSummary = originalPathSummary,
            mode = config.originalStorageMode,
            publicRelativePath = config.originalPublicRelativePath,
            defaultPublicHint = WatermarkConfig.DEFAULT_ORIGINAL_PUBLIC_PATH,
            onSelectMode = { mode ->
                if (mode == StorageMode.CustomFolder && config.originalCustomTreeUri.isNullOrBlank()) {
                    onPickOriginalFolder()
                } else {
                    onUpdateConfig { it.copy(originalStorageMode = mode) }
                }
            },
            onPublicPathChanged = { path -> onUpdateConfig { it.copy(originalPublicRelativePath = path) } },
            onPickCustomFolder = onPickOriginalFolder,
        )
    }

    SettingSwitch("写入 GPS EXIF 元数据", config.writeGpsExif) { v ->
        onUpdateConfig { it.copy(writeGpsExif = v) }
    }
}

@Composable
private fun SingleTargetStorageCard(
    heading: String,
    currentSummary: String,
    mode: StorageMode,
    publicRelativePath: String,
    defaultPublicHint: String,
    onSelectMode: (StorageMode) -> Unit,
    onPublicPathChanged: (String) -> Unit,
    onPickCustomFolder: () -> Unit,
) {
    var pathText by remember(publicRelativePath) { mutableStateOf(publicRelativePath) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(heading, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text("当前位置：$currentSummary", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB7C8BF))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StorageMode.entries.forEach { option ->
                    SelectableOptionButton(
                        label = option.label,
                        selected = mode == option,
                        compact = true,
                        onClick = { onSelectMode(option) },
                    )
                }
            }
            if (mode == StorageMode.PublicGallery) {
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = pathText,
                    onValueChange = {
                        pathText = it
                        onPublicPathChanged(it)
                    },
                    label = { Text("相册子目录（Pictures/ 或 DCIM/）") },
                    placeholder = { Text(defaultPublicHint) },
                    singleLine = true,
                )
            }
            OutlinedButton(
                onClick = onPickCustomFolder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Text(
                    if (mode == StorageMode.CustomFolder) "更换文件夹" else "通过系统文件管理器选择任意文件夹",
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun LogoSection(
    config: WatermarkConfig,
    onPickLogo: () -> Unit,
    onUpdateConfig: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
) {
    Text("Logo 选项", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    SettingSwitch("启用 Logo", config.showLogo) { v -> onUpdateConfig { it.copy(showLogo = v) } }
    if (!config.showLogo) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { onUpdateConfig { it.copy(logoSource = LogoSource.Company) } },
        ) {
            RadioButton(
                selected = config.logoSource == LogoSource.Company,
                onClick = { onUpdateConfig { it.copy(logoSource = LogoSource.Company) } },
            )
            Text("京湖集团 Logo (内置)")
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { onUpdateConfig { it.copy(logoSource = LogoSource.Custom) } },
        ) {
            RadioButton(
                selected = config.logoSource == LogoSource.Custom,
                onClick = { onUpdateConfig { it.copy(logoSource = LogoSource.Custom) } },
            )
            Text("自定义个人 Logo")
        }
        if (config.logoSource == LogoSource.Custom) {
            Button(onClick = onPickLogo, modifier = Modifier.padding(start = 32.dp, top = 2.dp)) {
                Icon(Icons.Default.Image, contentDescription = null)
                Text("选择个人图片", modifier = Modifier.padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Logo 位置", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogoPosition.entries.forEach { pos ->
                SelectableOptionButton(
                    label = pos.label,
                    selected = config.logoPosition == pos,
                    onClick = { onUpdateConfig { it.copy(logoPosition = pos) } },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Logo 颜色", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LogoColorOption.entries.forEach { colorOpt ->
                SelectableOptionButton(
                    label = colorOpt.label,
                    selected = config.logoColorOption == colorOpt,
                    compact = true,
                    onClick = { onUpdateConfig { it.copy(logoColorOption = colorOpt) } },
                )
            }
        }
    }
}

@Composable
private fun FieldsAndOpacitySection(
    config: WatermarkConfig,
    onUpdateConfig: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
) {
    Text("水印透明度", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OpacityLevel.entries.forEach { level ->
            SelectableOptionButton(
                label = level.label,
                selected = config.opacityLevel == level,
                compact = true,
                onClick = { onUpdateConfig { it.copy(opacityLevel = level) } },
            )
        }
    }
    SettingSwitch("显示时间", config.showTime) { v -> onUpdateConfig { it.copy(showTime = v) } }
    SettingSwitch("显示方位", config.showHeading) { v -> onUpdateConfig { it.copy(showHeading = v) } }
    SettingSwitch("显示经纬度", config.showCoordinates) { v -> onUpdateConfig { it.copy(showCoordinates = v) } }
    SettingSwitch("显示海拔", config.showAltitude) { v -> onUpdateConfig { it.copy(showAltitude = v) } }
    SettingSwitch("显示地点", config.showAddress) { v -> onUpdateConfig { it.copy(showAddress = v) } }
    SettingSwitch("显示天气", config.showWeather) { v -> onUpdateConfig { it.copy(showWeather = v) } }

    Spacer(Modifier.height(4.dp))
    Text(
        "说明：照片全程本机处理。私有目录不会被系统相册扫描；系统相册与自定义目录方便直接浏览或导出。",
        style = MaterialTheme.typography.bodySmall,
        color = Color(0xFFB7C8BF),
    )
}

@Composable
private fun SelectableOptionButton(
    label: String,
    selected: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val padding = if (compact) PaddingValues(horizontal = 10.dp, vertical = 6.dp) else PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    if (selected) {
        Button(onClick = onClick, contentPadding = padding) {
            Text(label, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge)
        }
    } else {
        OutlinedButton(onClick = onClick, contentPadding = padding) {
            Text(label, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
