package com.example.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.core.content.edit
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.PromptTemplateEntity

data class SnippetTemplate(
    val id: String,
    val title: String,
    val category: String,
    val description: String,
    val templateText: String,
    val isCustom: Boolean = false
)

val defaultSnippetTemplates = listOf(
    SnippetTemplate(
        id = "default_1",
        title = "Email Signature",
        category = "Email",
        description = "Standard professional email signature",
        templateText = "Best regards,\n[Your Name]\n[Your Title / Role]\nEmail: name@example.com | Phone: +1 234 567 890"
    ),
    SnippetTemplate(
        id = "default_2",
        title = "Quick Meeting Notes",
        category = "Notes",
        description = "Organized outline for meeting action items",
        templateText = "Meeting Title:\nAttendees:\n\nKey Decisions:\n1. \n\nAction Items:\n- [ ] Task 1"
    ),
    SnippetTemplate(
        id = "default_3",
        title = "Structured AI Prompt",
        category = "Prompt",
        description = "Clear Role + Context + Output Format prompt template",
        templateText = "Role: {role}\nContext: {task}\nConstraints: Keep output concise and actionable.\nOutput Format: {format}"
    ),
    SnippetTemplate(
        id = "default_4",
        title = "AI Code Reviewer",
        category = "Prompt",
        description = "Find bugs, security risks & clean fixes in code",
        templateText = "Review this {language} code for bugs, edge cases, and security issues. Return the fixed code and a short bullet list of fixes:\n\n```\n{code}\n```"
    ),
    SnippetTemplate(
        id = "default_5",
        title = "AI TL;DR & Action Plan",
        category = "Prompt",
        description = "Turn long text or notes into concise next steps",
        templateText = "Summarize the following in 3 bullets and list concrete action items for {audience}:\n\n\"\"\"\n{text}\n\"\"\""
    )
)

private val TEMPLATE_VAR_REGEX = "\\{([a-zA-Z0-9_ ]{1,32})\\}".toRegex()

fun extractTemplateVariables(templateText: String): List<String> {
    return TEMPLATE_VAR_REGEX.findAll(templateText)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()
}

fun fillTemplateVariables(templateText: String, values: Map<String, String>): String {
    return TEMPLATE_VAR_REGEX.replace(templateText) { matchResult ->
        val key = matchResult.groupValues[1].trim()
        val replacement = values[key]?.trim()
        if (!replacement.isNullOrEmpty()) replacement else matchResult.value
    }
}

@Composable
fun PromptTemplatesDialog(
    customTemplates: List<PromptTemplateEntity>,
    onSaveCustomTemplate: (title: String, category: String, description: String, templateText: String) -> Unit,
    onDeleteCustomTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
    onUseTemplate: (String) -> Unit
) {
    BackHandler { onDismiss() }

    val context = LocalContext.current
    val sharedPrefs = remember { context.getSharedPreferences("custom_snippets_prefs", Context.MODE_PRIVATE) }

    var deletedDefaultIds by remember { mutableStateOf(loadDeletedDefaultIds(sharedPrefs)) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddCustomDialog by remember { mutableStateOf(false) }
    var templateForVariables by remember { mutableStateOf<SnippetTemplate?>(null) }

    val customItems = remember(customTemplates) {
        customTemplates.map {
            SnippetTemplate(
                id = it.id,
                title = it.title,
                category = it.category,
                description = it.description,
                templateText = it.templateText,
                isCustom = true
            )
        }
    }

    val visibleDefaults = remember(deletedDefaultIds) {
        defaultSnippetTemplates.filter { it.id !in deletedDefaultIds }
    }

    val allTemplates = remember(customItems, visibleDefaults) {
        customItems + visibleDefaults
    }

    val filteredTemplates = remember(searchQuery, allTemplates) {
        allTemplates.filter { template ->
            searchQuery.isBlank() ||
                template.title.contains(searchQuery, ignoreCase = true) ||
                template.description.contains(searchQuery, ignoreCase = true) ||
                template.category.contains(searchQuery, ignoreCase = true) ||
                template.templateText.contains(searchQuery, ignoreCase = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .safeDrawingPadding()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* consume tap */ }
                .padding(4.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Default.Bookmark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Quick Templates & Prompts",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Reusable prompts & snippets ready to copy",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Search templates...", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = { showAddCustomDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        modifier = Modifier.testTag("new_template_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (filteredTemplates.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "No templates found",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Tap 'New' to save your own reusable prompt or snippet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = filteredTemplates,
                            key = { it.id },
                            contentType = { "template_card" }
                        ) { template ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = template.title,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            color = if (template.isCustom) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.primaryContainer
                                            },
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            Text(
                                                text = if (template.isCustom) "${template.category} • Custom" else template.category,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (template.isCustom) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                },
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    if (template.description.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = template.description,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = template.templateText,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(10.dp),
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (template.isCustom) {
                                                    onDeleteCustomTemplate(template.id)
                                                } else {
                                                    val updatedDeleted = deletedDefaultIds + template.id
                                                    deletedDefaultIds = updatedDeleted
                                                    saveDeletedDefaultIds(sharedPrefs, updatedDeleted)
                                                }
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Delete template",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }

                                        Button(
                                            onClick = {
                                                val vars = extractTemplateVariables(template.templateText)
                                                if (vars.isEmpty()) {
                                                    onUseTemplate(template.templateText)
                                                } else {
                                                    templateForVariables = template
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Use Template", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showAddCustomDialog) {
            AddCustomSnippetDialog(
                onDismiss = { showAddCustomDialog = false },
                onSave = { title, category, description, templateText ->
                    onSaveCustomTemplate(title, category, description, templateText)
                    showAddCustomDialog = false
                }
            )
        }

        templateForVariables?.let { target ->
            FillTemplateVariablesOverlay(
                template = target,
                onDismiss = { templateForVariables = null },
                onConfirm = { filledText ->
                    templateForVariables = null
                    onUseTemplate(filledText)
                }
            )
        }
    }
}

@Composable
private fun FillTemplateVariablesOverlay(
    template: SnippetTemplate,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    BackHandler { onDismiss() }
    val variables = remember(template.templateText) { extractTemplateVariables(template.templateText) }
    var values by remember(template.id) {
        mutableStateOf(variables.associateWith { "" })
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .safeDrawingPadding()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth(0.92f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* consume tap */ }
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = template.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Fill prompt variables below, or tap Copy As-Is.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                variables.forEach { variableName ->
                    OutlinedTextField(
                        value = values[variableName].orEmpty(),
                        onValueChange = { updated ->
                            values = values.toMutableMap().apply { put(variableName, updated) }
                        },
                        label = { Text(variableName.replaceFirstChar { it.uppercase() }) },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { onConfirm(template.templateText) }) {
                        Text("Copy As-Is")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(fillTemplateVariables(template.templateText, values)) },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Copy Prompt")
                    }
                }
            }
        }
    }
}

@Composable
fun AddCustomSnippetDialog(
    onDismiss: () -> Unit,
    onSave: (title: String, category: String, description: String, templateText: String) -> Unit
) {
    BackHandler { onDismiss() }

    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var templateText by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Prompt") }
    val categories = listOf("Prompt", "Notes", "Email", "Code", "Work")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .safeDrawingPadding()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth(0.92f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* consume tap */ }
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Create Prompt / Template",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title (e.g. Prompt Template)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Short Note (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = templateText,
                    onValueChange = { templateText = it },
                    label = { Text("Template Content") },
                    minLines = 4,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (title.isNotBlank() && templateText.isNotBlank()) {
                                onSave(title.trim(), selectedCategory, description.trim(), templateText.trim())
                            }
                        },
                        enabled = title.isNotBlank() && templateText.isNotBlank()
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

private fun loadDeletedDefaultIds(prefs: android.content.SharedPreferences): Set<String> {
    return prefs.getStringSet("deleted_default_ids", emptySet()) ?: emptySet()
}

private fun saveDeletedDefaultIds(prefs: android.content.SharedPreferences, ids: Set<String>) {
    prefs.edit { putStringSet("deleted_default_ids", ids) }
}
