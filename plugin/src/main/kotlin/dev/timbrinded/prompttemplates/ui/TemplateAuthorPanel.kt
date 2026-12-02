package dev.timbrinded.prompttemplates.ui

import com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import dev.timbrinded.prompttemplates.core.LinearPlaceholderParser
import dev.timbrinded.prompttemplates.core.PromptTemplateDraft
import dev.timbrinded.prompttemplates.core.PromptVariable
import dev.timbrinded.prompttemplates.core.PromptVariableType
import dev.timbrinded.prompttemplates.core.TemplateReconciler
import dev.timbrinded.prompttemplates.core.VariableEditorState
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.Box
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants

class TemplateAuthorPanel(
    private val project: Project,
    initialDraft: PromptTemplateDraft,
    private val onSave: (PromptTemplateDraft) -> Unit,
    private val onCancel: () -> Unit,
) : JPanel(BorderLayout()), Disposable {
    private val parser = LinearPlaceholderParser()
    private val reconciler = TemplateReconciler()
    private val variableState = VariableEditorState(initialDraft.variables, reconciler)
    private val draftId = initialDraft.id
    private val nameField = JBTextField(initialDraft.name)
    private val descriptionField = JBTextField(initialDraft.description.orEmpty())
    private val initialTags = initialDraft.tags
    private val initialTagText = initialTags.joinToString(", ")
    private val tagsField = JBTextField(initialTagText).apply { emptyText.text = "Separate tags with commas" }
    private val markdownEditor = EditorTextField(
        initialDraft.markdown,
        project,
        FileTypeManager.getInstance().getFileTypeByExtension("md"),
    )
    private val wordWrapToggle = JBCheckBox("Word wrap", true)
    private val contextExplanation = JBLabel().setAllowAutoWrapping(true).apply { isVisible = false }
    private val variableModel = DefaultListModel<PromptVariable>()
    private val variableList = JBList(variableModel)
    private val inspector = VariableInspectorPanel(
        onChanged = { variable -> updateSelected { variable } },
        onTypeChanged = { type -> changeSelectedType(type); loadInspector() },
        onRename = ::renameSelectedVariable,
    )
    private val variableActions = AuthorVariableActions(project, markdownEditor, variableState, this,
        refresh = ::refreshVariableSelection,
        explainContext = { text -> contextExplanation.text = text; contextExplanation.isVisible = text.isNotEmpty(); revalidate() },
        showError = ::showDiagnostic,
    )
    private val diagnostics = JBTextArea(2, 0).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        foreground = JBColor.RED
    }
    private val diagnosticScroll = JBScrollPane(diagnostics).apply {
        border = JBUI.Borders.empty()
        isVisible = false
    }
    private var unusedKeys = emptySet<String>()
    private lateinit var variableSection: JComponent
    private val initialSnapshot: AuthorEditSnapshot

    init {
        border = JBUI.Borders.empty(8)
        markdownEditor.setOneLineMode(false)
        markdownEditor.preferredSize = Dimension(JBUI.scale(520), JBUI.scale(240))
        markdownEditor.accessibleContext.accessibleName = "Template Markdown"
        markdownEditor.addSettingsProvider { editor ->
            editor.settings.isUseSoftWraps = wordWrapToggle.isSelected
            configurePromptEditorScrollbars(editor.scrollPane)
        }
        wordWrapToggle.addActionListener {
            markdownEditor.editor?.settings?.isUseSoftWraps = wordWrapToggle.isSelected
        }

        variableList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        variableList.accessibleContext.accessibleName = "Template variables"
        variableList.accessibleContext.accessibleDescription =
            "Alt+Up and Alt+Down change form order. Delete removes an unused variable."
        variableList.cellRenderer = object : ColoredListCellRenderer<PromptVariable>() {
            override fun customizeCellRenderer(
                list: JList<out PromptVariable>, value: PromptVariable, index: Int, selected: Boolean, hasFocus: Boolean,
            ) {
                append(value.key)
                append("  ${value.type.displayName.lowercase()}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                if (value.key in unusedKeys) append("  unused", SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
            }
        }
        variableList.addListSelectionListener { if (!it.valueIsAdjusting) loadInspector() }
        variableList.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), REMOVE_UNUSED_ACTION_KEY)
        variableList.actionMap.put(REMOVE_UNUSED_ACTION_KEY, object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = removeSelectedUnused()
        })

        add(createHeader(), BorderLayout.NORTH)
        add(createEditorAndVariables(), BorderLayout.CENTER)
        add(createFooter(), BorderLayout.SOUTH)

        reconcileVariables()
        PlaceholderHighlightController(markdownEditor, this, ::reconcileVariables)
        initialSnapshot = editSnapshot()
    }

    private fun createHeader(): JComponent = panel {
        row("Name:") { cell(nameField).align(AlignX.FILL) }
        row("Description:") { cell(descriptionField).align(AlignX.FILL) }
        row("Tags:") { cell(tagsField).align(AlignX.FILL) }
    }

    private fun createEditorAndVariables(): JComponent {
        val editorPanel = JPanel(BorderLayout(JBUI.scale(4), JBUI.scale(4)))
        editorPanel.border = JBUI.Borders.emptyTop(8)
        val editorActions = Box.createHorizontalBox().apply {
            add(ActionLink("Insert Variable…") { variableActions.insertVariable() })
            add(Box.createHorizontalStrut(JBUI.scale(16)))
            add(ActionLink("Extract as Variable…") { variableActions.extractVariable() })
        }
        val editorHeader = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(editorActions, BorderLayout.WEST)
            add(wordWrapToggle, BorderLayout.EAST)
            add(contextExplanation, BorderLayout.SOUTH)
        }
        editorPanel.add(editorHeader, BorderLayout.NORTH)
        editorPanel.add(markdownEditor, BorderLayout.CENTER)
        editorPanel.minimumSize = JBUI.size(0, 100)

        val variablePanel = JPanel(BorderLayout(JBUI.scale(8), JBUI.scale(8)))
        variablePanel.border = JBUI.Borders.empty(8, 0, 0, 0)
        val navigation = ToolbarDecorator.createDecorator(variableList)
            .disableAddAction()
            .setRemoveAction { removeSelectedUnused() }
            .setRemoveActionName("Remove Unused Variable")
            .setRemoveActionUpdater { variableList.selectedValue?.key in unusedKeys }
            .setMoveUpAction { moveVariable(-1) }
            .setMoveDownAction { moveVariable(1) }
            .createPanel()
            .apply { minimumSize = JBUI.size(0, 64) }

        val inspectorScroll = JBScrollPane(inspector).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            minimumSize = JBUI.size(0, 100)
            accessibleContext.accessibleName = "Variable inspector"
        }

        val variableSplitter = OnePixelSplitter(false, WIDE_LIST_PROPORTION)
        variableSplitter.firstComponent = navigation
        variableSplitter.secondComponent = inspectorScroll
        variableSplitter.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                val stacked = variableSplitter.width < JBUI.scale(560)
                if (variableSplitter.orientation != stacked) {
                    variableSplitter.orientation = stacked
                    variableSplitter.proportion = if (stacked) STACKED_LIST_PROPORTION else WIDE_LIST_PROPORTION
                }
            }
        })
        variablePanel.add(variableSplitter, BorderLayout.CENTER)
        variableSection = variablePanel

        val splitter = OnePixelSplitter(true, 0.45f)
        splitter.firstComponent = editorPanel
        splitter.secondComponent = variablePanel
        return splitter
    }

    private fun createFooter(): JComponent {
        val buttons = ResponsiveActionsPanel(FlowLayout.RIGHT)
        JButton("Cancel").also { button ->
            button.addActionListener { onCancel() }
            buttons.add(button)
        }
        JButton("Save Template").also { button ->
            button.putClientProperty(DarculaButtonUI.DEFAULT_STYLE_KEY, true)
            button.addActionListener { save() }
            buttons.add(button)
        }
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.emptyTop(8)
            add(diagnosticScroll, BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }
    }

    private fun reconcileVariables() {
        val result = variableState.reconcile(markdownEditor.text)
        val variables = variableState.variables
        unusedKeys = result.unusedKeys
        val selectedKey = variableList.selectedValue?.key
        variableModel.clear()
        variables.forEach(variableModel::addElement)
        val selectedIndex = variables.indexOfFirst { it.key == selectedKey }.takeIf { it >= 0 } ?: 0
        if (variables.isNotEmpty()) variableList.selectedIndex = selectedIndex
        variableSection.isVisible = variables.isNotEmpty()

        val parsed = parser.parse(markdownEditor.text)
        val messages = parsed.diagnostics.map { it.message } +
            result.unknownContextKeys.map { "Unknown context: $it" } +
            parsed.escapedVariablePlaceholders(markdownEditor.text, variables.map(PromptVariable::key).toSet()).map { it.message }
        showDiagnostic(messages.firstOrNull().orEmpty())
        revalidate()
        repaint()
    }

    private fun loadInspector() {
        inspector.showVariable(variableList.selectedValue)
    }

    private fun refreshVariableSelection(key: String?, focus: Boolean) {
        reconcileVariables()
        val index = variableState.variables.indexOfFirst { it.key == key }
        if (index >= 0) {
            variableList.selectedIndex = index
            variableList.ensureIndexIsVisible(index)
            if (focus) inspector.focusKey()
        }
    }

    private fun moveVariable(offset: Int) {
        val index = variableList.selectedIndex
        val destination = index + offset
        if (index !in variableState.variables.indices || destination !in variableState.variables.indices) return
        variableState.move(index, offset)
        variableModel.clear()
        variableState.variables.forEach(variableModel::addElement)
        variableList.selectedIndex = destination
        variableList.ensureIndexIsVisible(destination)
        variableList.requestFocusInWindow()
    }

    private fun updateSelected(transform: (PromptVariable) -> PromptVariable) {
        val index = variableList.selectedIndex
        if (index !in variableState.variables.indices) return
        variableState.updateAt(index, transform)
        variableModel.set(index, variableState.variables[index])
        variableList.selectedIndex = index
    }

    private fun changeSelectedType(type: PromptVariableType) {
        val index = variableList.selectedIndex
        if (index !in variableState.variables.indices) return
        variableState.changeTypeAt(index, type)
        variableModel.set(index, variableState.variables[index])
        variableList.selectedIndex = index
    }

    private fun removeSelectedUnused() {
        val variable = variableList.selectedValue?.takeIf { it.key in unusedKeys } ?: return
        variableState.remove(setOf(variable.key))
        reconcileVariables()
        variableList.requestFocusInWindow()
    }

    private fun renameSelectedVariable() {
        variableActions.renameVariable(variableList.selectedIndex, inspector.keyText.trim())
    }

    private fun save() {
        val parseResult = parser.parse(markdownEditor.text)
        val error = when {
            nameField.text.isBlank() -> "Template name is required."
            parseResult.diagnostics.isNotEmpty() -> parseResult.diagnostics.first().message
            else -> null
        }
        if (error != null) {
            showDiagnostic(error)
            return
        }
        onSave(currentDraft())
    }

    private fun showDiagnostic(message: String) {
        diagnostics.text = message
        diagnostics.accessibleContext.accessibleName = message
        diagnostics.caretPosition = 0
        diagnosticScroll.isVisible = message.isNotEmpty()
        revalidate()
    }

    internal fun confirmDiscardChanges(message: String = "Discard the unsaved changes to this template?"): Boolean {
        if (editSnapshot() == initialSnapshot) return true
        val discard = Messages.showDialog(
            project,
            message,
            "Unsaved Template",
            arrayOf("Discard", "Keep Editing"),
            1,
            Messages.getWarningIcon(),
        ) == Messages.YES
        if (!discard) nameField.requestFocusInWindow()
        return discard
    }

    private fun currentDraft() = PromptTemplateDraft(
        id = draftId,
        name = nameField.text,
        description = descriptionField.text,
        tags = if (tagsField.text == initialTagText) initialTags
        else tagsField.text.split(',').map(String::trim).filter(String::isNotEmpty),
        variables = variableState.variables,
        markdown = markdownEditor.text,
    )

    private fun editSnapshot() = AuthorEditSnapshot.capture(
        currentDraft(), tagsField.text, variableList.selectedValue, inspector.keyText, inspector.enumText,
    )

    override fun dispose() = Unit

    private companion object {
        const val REMOVE_UNUSED_ACTION_KEY = "remove-unused-variable"
        const val WIDE_LIST_PROPORTION = 0.28f
        const val STACKED_LIST_PROPORTION = 0.4f
    }
}
