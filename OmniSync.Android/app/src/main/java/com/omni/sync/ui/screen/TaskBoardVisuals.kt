package com.omni.sync.ui.screen

import omni.ui.OmniTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omni.sync.data.taskboard.TaskBoardTask
import com.omni.sync.data.taskboard.TaskBoardSnapshot
import androidx.compose.ui.graphics.lerp
import omni.ui.OmniColors
import omni.ui.OmniColorScheme

/** TaskBoard colour roles, mapped onto OmniUI tokens (omni.ui.OmniColors).
 * Status hues use the OmniUI semantic colours; "orange" is the ember accent text.
 */
internal object TaskBoardColors {
    val background = OmniColors.Bg
    val surface = OmniColors.Surface
    val card = OmniColors.Surface2
    val raised = OmniColors.Surface3
    val border = OmniColors.BorderStrong
    val muted = OmniColors.Muted
    val text = OmniColors.Text
    val blue = OmniColors.Info
    val blueDark = lerp(OmniColors.Surface2, OmniColors.Info, .25f)
    val green = OmniColors.Ok
    val greenDark = lerp(OmniColors.Surface2, OmniColors.Ok, .25f)
    val amber = OmniColors.Warn
    val orange = OmniColors.AccentText
    val teal = OmniColors.Categories[5]
    val amberDark = lerp(OmniColors.Surface2, OmniColors.Warn, .25f)
    val purple = OmniColors.Categories[4]
    val purpleDark = lerp(OmniColors.Surface2, OmniColors.Categories[4], .25f)
    val red = OmniColors.Bad
}

/** Semantic accents match desktop. Column tint is subordinate to urgent status. */
internal data class TaskBoardCardVisual(val accent: Color, val background: Color, val label: String)

internal fun taskBoardCardVisual(task: TaskBoardTask, board: TaskBoardSnapshot,
                                 queueMode: String?): TaskBoardCardVisual {
    val column = board.columns.firstOrNull { it.id == task.column }
    val waiting = board.waitingFor(task).isNotEmpty()
    val done = task.completed != null || column?.terminal == true
    return when {
        task.kind == "epic" ->
            TaskBoardCardVisual(TaskBoardColors.purple, TaskBoardColors.purpleDark, "Epic")
        done ->
            TaskBoardCardVisual(TaskBoardColors.muted, TaskBoardColors.surface, "Done")
        task.column == "blocked" || "blocked" in task.attention ->
            TaskBoardCardVisual(TaskBoardColors.red, lerp(TaskBoardColors.card, TaskBoardColors.red, .12f), "Blocked")
        task.kind == "for_user" || "needs-user" in task.attention ->
            TaskBoardCardVisual(TaskBoardColors.orange, lerp(TaskBoardColors.card, TaskBoardColors.orange, .12f), "For user")
        "priority" in task.attention ->
            TaskBoardCardVisual(TaskBoardColors.amber, lerp(TaskBoardColors.card, TaskBoardColors.amber, .12f), "Priority")
        waiting ->
            TaskBoardCardVisual(TaskBoardColors.amber, TaskBoardColors.card, "Waiting")
        task.claimedBy != null ->
            TaskBoardCardVisual(TaskBoardColors.green, lerp(TaskBoardColors.card, TaskBoardColors.green, .12f), "Claimed")
        queueMode == "queue" ->
            TaskBoardCardVisual(TaskBoardColors.teal, lerp(TaskBoardColors.card, TaskBoardColors.teal, .12f), "Queued")
        else -> {
            val tint = column?.color?.let { raw ->
                runCatching { Color(android.graphics.Color.parseColor(raw)) }.getOrNull()
            } ?: TaskBoardColors.blue
            TaskBoardCardVisual(tint, lerp(TaskBoardColors.card, tint, .07f),
                column?.name ?: "Task")
        }
    }
}

// TaskBoard uses the shared OmniUI scheme (was a desktop blue-slate palette).
private val taskBoardColorScheme = OmniColorScheme

@Composable
internal fun TaskBoardTheme(content: @Composable () -> Unit) {
    OmniTheme(colorScheme = taskBoardColorScheme, content = content)
}

@Composable
internal fun TaskBoardBadge(
    label: String,
    accent: Color = TaskBoardColors.blue,
    background: Color = TaskBoardColors.blueDark,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.border(1.dp, accent.copy(alpha = .24f), RoundedCornerShape(5.dp)),
        shape = RoundedCornerShape(5.dp),
        color = background,
        contentColor = accent
    ) {
        androidx.compose.material3.Text(
            label.uppercase(),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
