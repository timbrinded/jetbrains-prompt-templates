package dev.timbrinded.prompttemplates.ui

import com.intellij.ui.SimpleListCellRenderer
import dev.timbrinded.prompttemplates.core.PromptVariableType
import javax.swing.ListCellRenderer

internal val PromptVariableType.displayName: String
    get() = when (this) {
        PromptVariableType.TEXT -> "Text"
        PromptVariableType.MULTILINE -> "Multiline"
        PromptVariableType.ENUM -> "Enum"
    }

internal fun variableTypeRenderer(): ListCellRenderer<PromptVariableType> =
    SimpleListCellRenderer.create("") { it.displayName }
