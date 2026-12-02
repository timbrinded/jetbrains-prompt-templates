package dev.timbrinded.prompttemplates.ui

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.AnchorableComponent
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import dev.timbrinded.prompttemplates.core.EnumOption
import dev.timbrinded.prompttemplates.core.PromptVariable
import dev.timbrinded.prompttemplates.core.PromptVariableType
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.text.DefaultFormatter

/** Edits one variable; the author owns schema order, Markdown, and draft lifetime. */
internal class VariableInspectorPanel(
    private val onChanged: (PromptVariable) -> Unit,
    private val onTypeChanged: (PromptVariableType) -> Unit,
    onRename: () -> Unit,
) : JPanel(BorderLayout()), Scrollable {
    private val key = JBTextField().apply { accessibleContext.accessibleName = "Variable key" }
    private val rename = JButton("Rename")
    private val label = JBTextField()
    private val type = ComboBox(PromptVariableType.entries.toTypedArray()).apply { renderer = variableTypeRenderer() }
    private val required = JBCheckBox("Required")
    private val options = JBTextField().apply {
        emptyText.text = "Separate choices with semicolons"
        toolTipText = "Separate choices with semicolons. The selected choice is inserted unchanged."
    }
    private val enumDefault = ComboBox<EnumChoice>()
    // Text and Multiline defaults sit on separate rows, so each row has its own toggle in the label column.
    private val textHasDefault = defaultToggle()
    private val multilineHasDefault = defaultToggle()
    private val textDefault = JBTextField().apply { accessibleContext.accessibleName = "Default value" }
    private val multilineDefault = JBTextArea(3, 0).apply {
        lineWrap = true
        wrapStyleWord = true
        accessibleContext.accessibleName = "Default value"
        setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, textDefault.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS))
        setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, textDefault.getFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS))
    }
    private val placeholder = JBTextField()
    private val description = JBTextField()
    private val rows = JSpinner(SpinnerNumberModel(DEFAULT_MINIMUM_ROWS, 1, null, 1))
    private lateinit var renameCell: Cell<JButton>
    private lateinit var requiredCell: Cell<JBCheckBox>
    private lateinit var choicesRow: Row
    private lateinit var enumDefaultRow: Row
    private lateinit var textDefaultRow: Row
    private lateinit var textDefaultCell: Cell<JBTextField>
    private lateinit var multilineDefaultRow: Row
    private lateinit var multilineDefaultCell: Cell<JBTextArea>
    private lateinit var placeholderRow: Row
    private lateinit var rowsRow: Row
    private val labelColumn = mutableListOf<JComponent>(textHasDefault, multilineHasDefault)
    private var selected: PromptVariable? = null
    private var loading = false
    private var optionIdentities = emptyList<EnumOption>()
    private var preferredDefaultId: String? = null

    val keyText: String get() = key.text
    val enumText: String get() = options.text

    fun focusKey() { key.requestFocusInWindow() }

    init {
        val spacing = IntelliJSpacingConfiguration()
        val vertical = spacing.verticalComponentGap
        add(panel {
            row(columnLabel("Key:")) {
                // The gap belongs to Rename, so a hidden Rename leaves the key field as wide as the other fields.
                cell(key).align(AlignX.FILL).resizableColumn().customize(UnscaledGaps(top = vertical, bottom = vertical))
                renameCell = cell(rename)
                    .customize(UnscaledGaps(top = vertical, left = spacing.horizontalSmallGap, bottom = vertical))
                    .visible(false)
            }.layout(RowLayout.LABEL_ALIGNED)
            row(columnLabel("Label:")) { cell(label).align(AlignX.FILL) }
            row(columnLabel("Type:")) {
                cell(type)
                requiredCell = cell(required)
            }.layout(RowLayout.LABEL_ALIGNED)
            choicesRow = row(columnLabel("Choices:")) { cell(options).align(AlignX.FILL) }
            enumDefaultRow = row(columnLabel("Default value:")) { cell(enumDefault) }
            textDefaultRow = row {
                cell(textHasDefault).gap(RightGap.SMALL)
                textDefaultCell = cell(textDefault).align(AlignX.FILL)
            }
            multilineDefaultRow = row {
                cell(multilineHasDefault).gap(RightGap.SMALL).align(AlignY.TOP)
                multilineDefaultCell = scrollCell(multilineDefault).align(AlignX.FILL)
            }
            placeholderRow = row(columnLabel("Input placeholder:")) { cell(placeholder).align(AlignX.FILL) }
            row(columnLabel("Help text:")) { cell(description).align(AlignX.FILL) }
            rowsRow = row(columnLabel("Minimum rows:")) { cell(rows) }
        }, BorderLayout.NORTH)
        // Hidden rows would otherwise narrow the label column and move every field when the selection changes.
        val widest = labelColumn.maxBy { it.preferredSize.width }
        labelColumn.filter { it !== widest }.forEach { (it as AnchorableComponent).anchor = widest }
        // Commit each valid numeric edit immediately, so raw spinner text cannot escape the draft guard.
        val rowEditor = rows.editor as JSpinner.DefaultEditor
        (rowEditor.textField.formatter as DefaultFormatter).apply {
            allowsInvalid = false
            commitsOnValidEdit = true
        }
        listOf(key, rename, label, type, required, options, enumDefault, textHasDefault, textDefault, multilineHasDefault,
            multilineDefault, placeholder, description, rowEditor.textField).forEach { field ->
            field.addFocusListener(object : FocusAdapter() {
                override fun focusGained(event: FocusEvent) {
                    scrollRectToVisible(SwingUtilities.convertRectangle(field, Rectangle(field.size), this@VariableInspectorPanel))
                }
            })
        }
        key.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) { updateRenameVisibility() }
        })
        key.addActionListener { onRename() }
        rename.addActionListener { onRename() }
        label.document.addDocumentListener(listener { update { it.copy(label = label.text) } })
        description.document.addDocumentListener(listener { update { it.copy(description = description.text.ifBlank { null }) } })
        placeholder.document.addDocumentListener(listener { update { it.copy(placeholder = placeholder.text.ifEmpty { null }) } })
        textDefault.document.addDocumentListener(listener { if (textHasDefault.isSelected) update { it.copy(defaultValue = textDefault.text) } })
        multilineDefault.document.addDocumentListener(listener { if (multilineHasDefault.isSelected) update { it.copy(defaultValue = multilineDefault.text) } })
        listOf(textHasDefault to textDefault, multilineHasDefault to multilineDefault).forEach { (toggle, input) ->
            toggle.addActionListener {
                if (loading) return@addActionListener
                update { it.copy(defaultValue = input.text.takeIf { toggle.isSelected }) }
                showDefaultInputs()
                if (toggle.isSelected) input.requestFocusInWindow()
            }
        }
        type.addActionListener { if (!loading) (type.selectedItem as? PromptVariableType)?.let(onTypeChanged) }
        required.addActionListener { update { it.copy(required = required.isSelected) } }
        rows.addChangeListener {
            update { it.copy(minimumRows = (rows.value as Int).takeUnless { value -> value == DEFAULT_MINIMUM_ROWS }) }
        }
        options.document.addDocumentListener(listener {
            val choices = parseEnumOptionInput(options.text, optionIdentities)
            optionIdentities = (optionIdentities + choices).distinctBy { it.label }
            update { it.copy(required = true, options = choices,
                defaultValue = preferredDefaultId?.takeIf { id -> choices.any { it.id == id } } ?: choices.firstOrNull()?.id) }
            loadEnumDefault()
        })
        enumDefault.addActionListener {
            if (!loading) {
                preferredDefaultId = (enumDefault.selectedItem as? EnumChoice)?.id
                update { it.copy(defaultValue = preferredDefaultId) }
            }
        }
    }

    fun showVariable(variable: PromptVariable?) {
        selected = variable
        optionIdentities = variable?.options.orEmpty()
        preferredDefaultId = variable?.defaultValue
        loading = true
        try {
            key.text = variable?.key.orEmpty()
            label.text = variable?.label.orEmpty()
            type.selectedItem = variable?.type ?: PromptVariableType.TEXT
            required.isSelected = variable?.required ?: true
            description.text = variable?.description.orEmpty()
            options.text = variable?.options?.joinToString("; ") { it.label }.orEmpty()
            textHasDefault.isSelected = variable?.defaultValue != null
            multilineHasDefault.isSelected = textHasDefault.isSelected
            textDefault.text = variable?.defaultValue.orEmpty()
            multilineDefault.text = variable?.defaultValue.orEmpty()
            placeholder.text = variable?.placeholder.orEmpty()
            rows.value = variable?.minimumRows ?: DEFAULT_MINIMUM_ROWS
            val enum = variable?.type == PromptVariableType.ENUM
            val multiline = variable?.type == PromptVariableType.MULTILINE
            requiredCell.visible(!enum)
            choicesRow.visible(enum)
            enumDefaultRow.visible(enum)
            textDefaultRow.visible(variable?.type == PromptVariableType.TEXT)
            multilineDefaultRow.visible(multiline)
            placeholderRow.visible(!enum)
            rowsRow.visible(multiline)
            showDefaultInputs()
            updateRenameVisibility()
        } finally { loading = false }
        loadEnumDefault()
        revalidate()
        repaint()
    }

    private fun loadEnumDefault() {
        loading = true
        try {
            val choices = selected?.let(::enumChoices).orEmpty()
            enumDefault.model = DefaultComboBoxModel(choices.toTypedArray())
            enumDefault.selectedItem = choices.firstOrNull { it.id == selected?.defaultValue }
        } finally { loading = false }
    }

    /** An absent default has no value to edit, so its input is hidden rather than disabled. */
    private fun showDefaultInputs() {
        textDefaultCell.visible(textHasDefault.isSelected)
        multilineDefaultCell.visible(multilineHasDefault.isSelected)
        revalidate()
    }

    /** Rename appears only while the key field holds an unapplied change; Enter applies it too. */
    private fun updateRenameVisibility() {
        renameCell.visible(selected?.let { key.text.trim() != it.key } ?: false)
        revalidate()
    }

    // The inspector scrolls vertically only; fields narrow with the viewport instead of overflowing it.
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = JBUI.scale(16)
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false

    private fun columnLabel(text: String) = JBLabel(text).also(labelColumn::add)

    private fun defaultToggle() = JBCheckBox("Default value").apply {
        toolTipText = "Checked with an empty value stores an explicit empty default. Unchecked stores no default."
    }

    private fun update(transform: (PromptVariable) -> PromptVariable) {
        if (loading) return
        selected = selected?.let(transform)?.also(onChanged)
    }

    private fun listener(block: () -> Unit) = object : DocumentAdapter() {
        override fun textChanged(event: DocumentEvent) { if (!loading) block() }
    }
}
