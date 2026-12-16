@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.elio.jianyu.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elio.jianyu.network.AiModel
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.ApiKeySummary

@Composable
fun AiManagementScreen(
    uiState: AiManagementUiState,
    onBack: () -> Unit,
    onSelectProvider: (AiUseCase, AiProvider) -> Unit,
    onSelectModel: (AiUseCase, AiModel) -> Unit,
    onSelectKeyProvider: (AiProvider) -> Unit,
    onInputChange: (String) -> Unit,
    onImport: () -> Unit,
    onToggleKey: (ApiKeySummary, Boolean) -> Unit,
    onValidateKey: (ApiKeySummary) -> Unit,
    onRequestDeleteKey: (ApiKeySummary) -> Unit,
    onRequestClearProviderKeys: () -> Unit,
    onDismissConfirmation: () -> Unit,
    onConfirmDeleteKey: (ApiKeySummary) -> Unit,
    onConfirmClearProviderKeys: () -> Unit,
) {
    var selectedUseCase by remember { mutableStateOf<AiUseCase?>(null) }
    var keySheetProvider by remember { mutableStateOf<AiProvider?>(null) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("api_key_manager"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag(AiManagementTestTags.ROOT),
        ) {
            SettingsTopBar(title = "AI 管理", onBack = onBack)
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(AiManagementTestTags.CONTENT),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item {
                    SectionHeader(
                        title = "模型配置",
                        description = "为不同 AI 任务选择使用的模型。",
                    )
                }
                item {
                    ModelConfigurationCard(
                        uiState = uiState,
                        onOpenUseCase = { selectedUseCase = it },
                    )
                }
                item {
                    Text(
                        text = "API Key",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                item {
                    ProviderKeyCard(
                        uiState = uiState,
                        onOpenProvider = { provider ->
                            onSelectKeyProvider(provider)
                            keySheetProvider = provider
                        },
                    )
                }
                item {
                    ModelInfoCard()
                }
                item { Spacer(modifier = Modifier.height(4.dp)) }
            }
        }
    }

    selectedUseCase?.let { useCase ->
        ModelSelectionSheet(
            useCase = useCase,
            selectedModel = uiState.configuration.modelFor(useCase),
            onDismiss = { selectedUseCase = null },
            onSelectProvider = { provider -> onSelectProvider(useCase, provider) },
            onSelectModel = { model ->
                onSelectModel(useCase, model)
                selectedUseCase = null
            },
        )
    }

    keySheetProvider?.let { provider ->
        ProviderKeyManagementSheet(
            provider = provider,
            uiState = uiState,
            onDismiss = { keySheetProvider = null },
            onInputChange = onInputChange,
            onImport = onImport,
            onToggleKey = onToggleKey,
            onValidateKey = onValidateKey,
            onRequestDeleteKey = onRequestDeleteKey,
            onRequestClearProviderKeys = onRequestClearProviderKeys,
        )
    }

    AiManagementConfirmationDialog(
        confirmation = uiState.confirmation,
        provider = uiState.keyProvider,
        onDismiss = onDismissConfirmation,
        onConfirmDelete = onConfirmDeleteKey,
        onConfirmClear = onConfirmClearProviderKeys,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    description: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelConfigurationCard(
    uiState: AiManagementUiState,
    onOpenUseCase: (AiUseCase) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        AiUseCase.entries.forEachIndexed { index, useCase ->
            ModelUseCaseRow(
                useCase = useCase,
                model = uiState.configuration.modelFor(useCase),
                onClick = { onOpenUseCase(useCase) },
            )
            if (index != AiUseCase.entries.lastIndex) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
private fun ModelUseCaseRow(
    useCase: AiUseCase,
    model: AiModel,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag(AiManagementTestTags.useCase(useCase.name))
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = useCase.displayName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = useCase.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
        ) {
            Text(
                text = model.displayName,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelInfoCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.34f),
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(18.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "模型说明",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "联网检索仅显示支持 Google Search 的 Gemini 模型。嵌入与 Live 语音使用固定模型，不需要在这里配置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModelSelectionSheet(
    useCase: AiUseCase,
    selectedModel: AiModel,
    onDismiss: () -> Unit,
    onSelectProvider: (AiProvider) -> Unit,
    onSelectModel: (AiModel) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .testTag(AiManagementTestTags.MODEL_SHEET)
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "选择${useCase.displayName}模型",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = useCase.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (useCase.supportedProviders.size > 1) {
                Text(
                    text = "提供商",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    useCase.supportedProviders.forEach { provider ->
                        FilterChip(
                            selected = selectedModel.provider == provider,
                            onClick = { onSelectProvider(provider) },
                            label = { Text(provider.displayName) },
                            modifier = Modifier.testTag(
                                AiManagementTestTags.provider("${useCase.name}_${provider.name}"),
                            ),
                        )
                    }
                }
            }

            Text(
                text = "模型",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            val models = AiModel.entries.filter { model ->
                model.provider == selectedModel.provider && useCase.supportsModel(model)
            }
            models.forEachIndexed { index, model ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectModel(model) }
                        .testTag(AiManagementTestTags.model("${useCase.name}_${model.name}"))
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = model == selectedModel,
                        onClick = { onSelectModel(model) },
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (model == selectedModel) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text(
                            text = model.provider.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (index != models.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun AiManagementConfirmationDialog(
    confirmation: AiManagementConfirmation?,
    provider: AiProvider,
    onDismiss: () -> Unit,
    onConfirmDelete: (ApiKeySummary) -> Unit,
    onConfirmClear: () -> Unit,
) {
    when (confirmation) {
        is AiManagementConfirmation.Delete -> AlertDialog(
            modifier = Modifier.testTag(AiManagementTestTags.DELETE_CONFIRM),
            onDismissRequest = onDismiss,
            title = { Text("删除 ${confirmation.summary.displayName}？") },
            text = { Text("删除后无法恢复完整 Key，需要重新导入。") },
            confirmButton = {
                TextButton(onClick = { onConfirmDelete(confirmation.summary) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
        AiManagementConfirmation.ClearProviderKeys -> AlertDialog(
            modifier = Modifier.testTag(AiManagementTestTags.CLEAR_CONFIRM),
            onDismissRequest = onDismiss,
            title = { Text("清空全部 ${provider.displayName} Key？") },
            text = { Text("此操作无法撤销；见域和伙伴共用的该提供商 Key 都将被删除，另一个提供商不受影响。") },
            confirmButton = {
                TextButton(onClick = onConfirmClear) {
                    Text("全部删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
        null -> Unit
    }
}
