package com.archstone.connect.ui.design

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.archstone.connect.ui.theme.Crm

/** Field colours (web .field): surface fill, hairline border that turns brand on focus, muted placeholder. */
@Composable
fun crmFieldColors(): TextFieldColors {
    val c = Crm.colors
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = c.surface, unfocusedContainerColor = c.surface, disabledContainerColor = c.surface2,
        focusedBorderColor = c.brand, unfocusedBorderColor = mix(c.muted, 0.7f, c.line), errorBorderColor = c.danger,
        focusedLabelColor = c.brandInk, unfocusedLabelColor = c.muted, cursorColor = c.brand,
        focusedLeadingIconColor = c.brandInk, unfocusedLeadingIconColor = c.muted,
        focusedTrailingIconColor = c.body, unfocusedTrailingIconColor = c.muted,
        focusedTextColor = c.ink, unfocusedTextColor = c.ink,
        focusedPlaceholderColor = c.muted, unfocusedPlaceholderColor = c.muted,
    )
}

/** A text box with its label inside (it floats up when typing), 12dp corners, 16sp text so phones never zoom. */
@Composable
fun CrmTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: String? = null,
    isError: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = leadingIcon?.let { { Icon(it, null) } },
        trailingIcon = trailing,
        supportingText = supporting?.let { { Text(it, style = CrmText.hint) } },
        isError = isError,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        textStyle = CrmText.body.copy(fontSize = 16.sp),
        shape = CrmShape.field,
        colors = crmFieldColors(),
    )
}

/** A password box with a show/hide eye (web PasswordInput). Never pre-filled, never saved. */
@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String, imeAction: ImeAction = ImeAction.Done, onDone: () -> Unit = {}) {
    var show by rememberSaveable { mutableStateOf(false) }
    CrmTextField(
        value = value,
        onValueChange = onChange,
        label = label,
        leadingIcon = Icons.Outlined.Lock,
        trailing = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "Hide password" else "Show password")
            }
        },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }),
    )
}

/** The search box at the top of lists: a magnifier, a clear button, pill-rounded. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, onSearch: () -> Unit = {}) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Clear, "Clear search") } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        textStyle = CrmText.body.copy(fontSize = 16.sp),
        shape = CrmShape.bigButton,
        colors = crmFieldColors(),
    )
}

/** An on/off switch (web Switch): solid brand track when on, grey when off, white thumb. 48dp target. */
@Composable
fun CrmSwitch(checked: Boolean, onChange: (Boolean) -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Crm.colors
    val x = animateDpAsState(if (checked) 20.dp else 0.dp, tween(Motion.base, easing = Motion.out), label = "thumb")
    Box(
        modifier.size(width = 52.dp, height = 48.dp)
            .semantics { this.selected = checked; contentDescription = label }
            .clickable(enabled = enabled, role = Role.Switch, onClickLabel = label) { onChange(!checked) }
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(width = 44.dp, height = 24.dp).clip(CrmShape.chip)
                .background(if (checked) c.brand else mix(c.muted, 0.75f, c.surface)),
        ) {
            Box(Modifier.padding(2.dp).offset { IntOffset(x.value.roundToPx(), 0) }.size(20.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White))
        }
    }
}

/** A row with a title, an optional line under it and a [CrmSwitch] on the right; the whole row toggles. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, line: String? = null, enabled: Boolean = true) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = CrmText.rowTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = Crm.colors.ink)
            if (line != null) Text(line, style = CrmText.hint, color = Crm.colors.muted)
        }
        CrmSwitch(checked, onChange, title, enabled = enabled)
    }
}

/** A tick box row: the whole row is the target. */
@Composable
fun CheckRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, line: String? = null) {
    val c = Crm.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange, colors = CheckboxDefaults.colors(checkedColor = c.brand, checkmarkColor = c.onBrand, uncheckedColor = c.muted))
        Column {
            Text(title, style = CrmText.body.copy(fontSize = 16.sp), color = c.ink)
            if (line != null) Text(line, style = CrmText.hint, color = c.muted)
        }
    }
}

/** One option of a [Segmented] switcher. */
data class SegmentOption<T>(val value: T, val label: String, val count: Int? = null, val icon: ImageVector? = null)

/** A switcher with a sliding pill for two to four choices (web Segmented). 50dp tall with 44dp options. */
@Composable
fun <T> Segmented(options: List<SegmentOption<T>>, value: T, onChange: (T) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    val index = options.indexOfFirst { it.value == value }.coerceAtLeast(0)
    val dark = crmDark()
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape).background(mix(c.ink, if (dark) 0.05f else 0.07f, c.surface)).padding(3.dp)) {
        val w = maxWidth / options.size.coerceAtLeast(1)
        val x = animateDpAsState(w * index, tween(Motion.base, easing = Motion.out), label = "seg")
        Box(
            Modifier.offset { IntOffset(x.value.roundToPx(), 0) }.width(w).height(44.dp).shadow(if (dark) 0.dp else 2.dp, RoundedCornerShape(13.dp)).clip(RoundedCornerShape(13.dp))
                .background(if (dark) mix(c.ink, 0.17f, c.surface) else c.surface),
        )
        Row(Modifier.fillMaxWidth().height(44.dp)) {
            options.forEach { o ->
                val on = o.value == value
                Row(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(13.dp))
                        .semantics { selected = on }
                        .clickable(role = Role.RadioButton) { onChange(o.value) },
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (o.icon != null) { Icon(o.icon, null, Modifier.size(16.dp), tint = if (on) c.ink else c.muted); Spacer(Modifier.width(6.dp)) }
                    Text(o.label, style = CrmText.chip.copy(fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal), color = if (on) c.ink else c.muted, maxLines = 1)
                    if (o.count != null) { Spacer(Modifier.width(5.dp)); Text(o.count.toString(), style = CrmText.count, color = if (on) c.ink else c.muted) }
                }
            }
        }
    }
}

