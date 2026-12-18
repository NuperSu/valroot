package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.MinimumTouchTarget
import io.valroot.ui.TouchTarget
import io.valroot.ui.ValrootDesignTheme
import io.valroot.ui.model.ModelPortfolioSummary
import io.valroot.ui.model.ModelPortfolioSummaryState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class ModelPage(
    val label: String,
) {
    MAIN("Markets"),
    PORTFOLIO("Portfolio"),
    INSIGHTS("Analysis"),
    ACTIVITY("Activity"),
    ACCOUNTS("Accounts"),
    FAVORITES("Favorites"),
    ALERTS("Alerts"),
    MORE("More"),
}

internal val ModelPage.navigationIcon: String get() = if (this == ModelPage.MAIN) "markets" else name.lowercase()

private fun ModelPage.visibleSelection(navigation: List<ModelPage>): ModelPage =
    if (this !in navigation && ModelPage.MORE in navigation) ModelPage.MORE else this

data class ModelShellState(
    val page: ModelPage,
    val title: String,
    val showBack: Boolean = false,
    val refreshing: Boolean = false,
    val menuItems: List<String> = listOf("Accounts", "Settings"),
    val sidebarFooter: String? = null,
    val dark: Boolean = true,
    val refreshQueued: Boolean = false,
    /** A refresh button in the header; off where pulling the page down refreshes. */
    val showRefresh: Boolean = true,
    /** Pulling the page down refreshes prices: on a phone, on the market and portfolio pages; never in Settings or Accounts. */
    val pullToRefresh: Boolean = true,
    /** Settings is open: the desktop sidebar marks its Settings entry. */
    val settingsOpen: Boolean = false,
    /** Lazy tool pages own their scrolling. */
    val scrollContent: Boolean = true,
    val desktopChrome: Boolean = false,
    val pinSettings: Boolean = false,
    val navigation: List<ModelPage> = listOf(ModelPage.PORTFOLIO, ModelPage.MAIN, ModelPage.INSIGHTS, ModelPage.MORE),
)

/** True in a window too short for more than a few lines, such as a phone in landscape: pages keep their notices brief. */
val LocalShortWindow = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalDesktopRail = androidx.compose.runtime.compositionLocalOf { false }

@Composable
fun ModelTheme(
    dark: Boolean = true,
    content: @Composable () -> Unit,
) = ValrootDesignTheme(dark, content)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelShell(
    state: ModelShellState,
    onPage: (ModelPage) -> Unit,
    onBack: () -> Unit,
    onMenu: (String) -> Unit,
    onRefresh: () -> Unit,
    onAdd: (() -> Unit)? = null,
    statusContent: @Composable () -> Unit = {},
    /** Opens coin search; null where the page has none. */
    onSearch: (() -> Unit)? = null,
    toolActions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.(wide: Boolean, short: Boolean) -> Unit,
) {
    ModelTheme(state.dark) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints {
                // The production desktop host uses explicit toolbar refresh rather than touch pull-to-refresh.
                val desktop = state.desktopChrome && maxWidth >= 700.dp
                val compactDesktop = desktop && maxWidth < 1024.dp
                val compactToolbar = desktop && (compactDesktop || LocalDensity.current.fontScale > 1.25f)
                val desktopGutter = if (compactDesktop) 20.dp else 32.dp
                val bodyWidth = maxWidth - desktopNavigationWidth(compactDesktop) - desktopGutter * 2
                val wide = if (desktop) bodyWidth >= 760.dp else maxWidth >= 850.dp
                val viewportMax =
                    when {
                        desktop -> 1320.dp
                        wide -> 1120.dp
                        else -> 680.dp
                    }
                val bodyGutter =
                    when {
                        desktop -> desktopGutter
                        wide -> 32.dp
                        else -> 16.dp
                    }
                val short = maxHeight < 850.dp
                // A phone in landscape is too short for a bottom bar: destinations move to a narrow rail at the side.
                val rail = !wide && maxHeight < 480.dp && maxWidth > maxHeight
                val shortWindow = maxHeight < 480.dp
                Row(Modifier.fillMaxSize()) {
                    if (desktop) {
                        ModelDesktopNavigation(state, compactDesktop, onPage, onMenu)
                    } else if (wide) {
                        SideNavigation(
                            state.page,
                            state.navigation,
                            onPage,
                            state.sidebarFooter,
                            state.settingsOpen,
                            if (!state.pinSettings && "Settings" in state.menuItems) ({ onMenu("Settings") }) else null,
                        )
                    }
                    if (!desktop && rail) RailNavigation(state.page, state.navigation, onPage)
                    Column(Modifier.weight(1f)) {
                        if (desktop) {
                            Box(
                                Modifier
                                    .widthIn(max = viewportMax)
                                    .fillMaxWidth()
                                    .align(Alignment.CenterHorizontally)
                                    .padding(horizontal = desktopGutter),
                            ) {
                                ModelDesktopToolbar(state, compactToolbar, onBack, onRefresh, onAdd, onSearch, toolActions)
                            }
                            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        } else {
                            // On wide windows the bar spans the content column, so its controls line up with the page.
                            Box(
                                Modifier
                                    .widthIn(max = if (wide) 1120.dp else Dp.Infinity)
                                    .fillMaxWidth()
                                    .align(Alignment.CenterHorizontally)
                                    .padding(horizontal = if (wide) 20.dp else 0.dp),
                            ) {
                                ModelHeader(
                                    if (state.settingsOpen && state.title == "Settings") ModelPage.MORE.label else state.title,
                                    state.showBack,
                                    onBack,
                                    onMenu,
                                    onRefresh,
                                    state.menuItems,
                                    state.refreshQueued,
                                    state.refreshing,
                                    onAdd,
                                    onSearch,
                                    state.showRefresh,
                                    toolActions,
                                )
                            }
                        }
                        RefreshablePage(
                            state.pullToRefresh,
                            state.refreshing,
                            { if (!state.refreshQueued && !state.refreshing) onRefresh() },
                            Modifier.weight(1f).fillMaxWidth(),
                        ) {
                            key(state.page, state.title) {
                                CompositionLocalProvider(LocalShortWindow provides shortWindow, LocalDesktopRail provides desktop) {
                                    Column(
                                        Modifier
                                            .widthIn(max = viewportMax)
                                            .fillMaxWidth()
                                            .align(Alignment.TopCenter)
                                            .then(
                                                if (state.scrollContent) {
                                                    Modifier.verticalScroll(
                                                        rememberScrollState(),
                                                    )
                                                } else {
                                                    Modifier.fillMaxHeight()
                                                },
                                            ).testTag("model-content")
                                            .padding(horizontal = bodyGutter)
                                            .padding(top = 12.dp, bottom = 24.dp),
                                        verticalArrangement = Arrangement.spacedBy(22.dp),
                                    ) { content(wide, short) }
                                }
                            }
                        }
                        statusContent()
                        if (!desktop && !wide && !rail) BottomNavigation(state.page, state.navigation, onPage)
                    }
                }
            }
        }
    }
}

/** The page body: pulled down to refresh when [enabled], otherwise a plain box. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RefreshablePage(
    enabled: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    if (enabled) {
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = modifier.testTag("pull-to-refresh"),
            content = content,
        )
    } else {
        Box(modifier, content = content)
    }
}

@Composable
private fun ModelHeader(
    title: String,
    back: Boolean,
    onBack: () -> Unit,
    menu: (String) -> Unit,
    refresh: () -> Unit,
    menuItems: List<String>,
    refreshQueued: Boolean,
    refreshing: Boolean,
    onAdd: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    showRefresh: Boolean,
    toolActions: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // The title is centred on the whole bar when it fits, so it stays in place whether or not a page adds controls; a
    // long title on a narrow screen uses all the room between the controls actually present.
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val largeText = LocalDensity.current.fontScale >= 1.8f
    androidx.compose.ui.layout.Layout(
        modifier = Modifier.fillMaxWidth().height(if (largeText) 92.dp else 64.dp).padding(horizontal = 12.dp),
        content = {
            ModelHeaderStart(back, onBack, menu, menuItems, expanded) { expanded = it }
            Text(
                title,
                fontSize = if (largeText) 18.sp else 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = if (largeText) 2 else 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            ModelHeaderEnd(refresh, refreshQueued, refreshing, onAdd, onSearch, showRefresh, toolActions)
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[2].measure(loose)
        val width = constraints.maxWidth
        val room = (width - start.width - end.width - 2 * gap).coerceAtLeast(0)
        val text = measurables[1].measure(loose.copy(maxWidth = room))
        val x =
            ((width - text.width) / 2).coerceIn(
                start.width + gap,
                (width - end.width - gap - text.width).coerceAtLeast(
                    start.width + gap,
                ),
            )
        val height = constraints.maxHeight
        layout(width, height) {
            start.placeRelative(0, (height - start.height) / 2)
            text.placeRelative(x, (height - text.height) / 2)
            end.placeRelative(width - end.width, (height - end.height) / 2)
        }
    }
}

/** The header's start control: back, or the settings menu. */
@Composable
private fun ModelHeaderStart(
    back: Boolean,
    onBack: () -> Unit,
    menu: (String) -> Unit,
    menuItems: List<String>,
    expanded: Boolean,
    setExpanded: (Boolean) -> Unit,
) {
    Box {
        if (!back && menuItems.isEmpty()) return@Box
        TouchTarget(
            target =
                Modifier
                    .clickable(role = Role.Button) {
                        // A single destination opens directly instead of through a one-item menu.
                        if (back) {
                            onBack()
                        } else if (menuItems.size == 1) {
                            menu(menuItems.single())
                        } else {
                            setExpanded(true)
                        }
                    }.semantics {
                        contentDescription =
                            if (back) {
                                "Back"
                            } else if (menuItems.size == 1) {
                                menuItems.single()
                            } else {
                                "Settings and tools"
                            }
                    }.testTag(if (back) "model-back" else "model-menu"),
        ) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                if (back) {
                    // An icon, not text: it keeps its size when the system text size is enlarged.
                    Text(
                        "‹",
                        fontSize = (32 / LocalDensity.current.fontScale).sp,
                    )
                } else {
                    ModelIcon("settings", Modifier.size(24.dp), MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        DropdownMenu(expanded, { setExpanded(false) }) {
            menuItems.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    setExpanded(false)
                    menu(name)
                })
            }
        }
    }
}

/** The header's end controls: search and add, when the page has them, and refresh where pulling down does not refresh. */
@Composable
private fun ModelHeaderEnd(
    refresh: () -> Unit,
    refreshQueued: Boolean,
    refreshing: Boolean,
    onAdd: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    showRefresh: Boolean,
    toolActions: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onSearch != null) SearchButton(onSearch)
        if (onAdd != null) AddButton(onAdd)
        if (showRefresh) RefreshButton(refresh, refreshQueued, refreshing)
        toolActions()
    }
}

@Composable
private fun RefreshButton(
    refresh: () -> Unit,
    refreshQueued: Boolean,
    refreshing: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = refresh,
            enabled = !refreshQueued && !refreshing,
            modifier =
                Modifier
                    .semantics {
                        contentDescription =
                            when {
                                refreshQueued -> "Price refresh queued"
                                refreshing -> "Refreshing prices"
                                else -> "Refresh prices"
                            }
                    }.testTag("model-refresh"),
        ) {
            when {
                refreshQueued -> Text("Queued", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                refreshing -> Text("Refreshing", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                else -> Text("↻", color = MaterialTheme.colorScheme.onSurface, fontSize = 25.sp)
            }
        }
    }
}

@Composable
private fun NavigationItem(
    item: ModelPage,
    page: ModelPage,
    select: (ModelPage) -> Unit,
    modifier: Modifier,
) {
    val tint = if (page == item) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier
            .heightIn(min = 52.dp)
            .selectable(selected = page == item, role = Role.Tab) {
                select(item)
            }.testTag(
                "model-${item.name}",
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        ModelIcon(item.navigationIcon, Modifier.size(21.dp), tint)
        Text(
            item.label,
            modifier = Modifier.fillMaxWidth(),
            color = tint,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun BottomNavigation(
    page: ModelPage,
    navigation: List<ModelPage>,
    select: (ModelPage) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        val fontScale = LocalDensity.current.fontScale
        val perRow =
            when {
                navigation.size >= 4 && maxWidth <= 360.dp && fontScale >= 1.8f -> (navigation.size + 1) / 2
                navigation.size == 5 && maxWidth <= 400.dp && fontScale >= 1.35f -> 3
                else -> navigation.size.coerceAtLeast(1)
            }
        val selected = page.visibleSelection(navigation)
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            navigation.chunked(perRow).forEach { destinations ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    destinations.forEach { item -> NavigationItem(item, selected, select, Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun RailNavigation(
    page: ModelPage,
    navigation: List<ModelPage>,
    select: (ModelPage) -> Unit,
) {
    Column(
        Modifier
            .width(84.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        val selected = page.visibleSelection(navigation)
        navigation.forEach { item -> NavigationItem(item, selected, select, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun SideNavigation(
    page: ModelPage,
    navigation: List<ModelPage>,
    select: (ModelPage) -> Unit,
    footer: String?,
    settingsOpen: Boolean,
    onSettings: (() -> Unit)?,
) {
    Column(Modifier.width(210.dp).fillMaxHeight().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "valroot",
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 34.dp),
        )
        val selected = page.visibleSelection(navigation)
        navigation.forEach { item ->
            SideNavigationItem(
                item.label,
                item.navigationIcon,
                selected == item && (!settingsOpen || item == ModelPage.MORE),
                "model-${item.name}",
            ) {
                select(item)
            }
        }
        onSettings?.let { SideNavigationItem("Settings", "settings", settingsOpen, "model-SETTINGS", it) }
        Spacer(Modifier.weight(1f))
        footer?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp) }
    }
}

@Composable
private fun SideNavigationItem(
    label: String,
    icon: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .testTag(tag)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ModelIcon(icon, Modifier.size(22.dp), color)
        Text(label, fontSize = 14.sp, color = color)
    }
}

@Composable
internal fun ModelIcon(
    name: String,
    modifier: Modifier,
    tint: Color,
) {
    // Icons are decorative: each caller pairs them with a text label or a content description on the parent.
    Canvas(modifier.clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        val s = 1.7.dp.toPx()

        fun line(
            x: Float,
            y: Float,
            xx: Float,
            yy: Float,
        ) = drawLine(tint, Offset(x * w, y * h), Offset(xx * w, yy * h), s, StrokeCap.Round)
        when (name) {
            "activity" -> {
                line(.12f, .33f, .86f, .33f)
                line(.7f, .17f, .86f, .33f)
                line(.7f, .49f, .86f, .33f)
                line(.86f, .68f, .12f, .68f)
                line(.28f, .52f, .12f, .68f)
                line(.28f, .84f, .12f, .68f)
            }
            "more" -> listOf(.22f, .5f, .78f).forEach { drawCircle(tint, s * .8f, Offset(w * it, h * .5f)) }
            "add" -> {
                line(.5f, .16f, .5f, .84f)
                line(.16f, .5f, .84f, .5f)
            }
            "bell", "alerts" -> {
                drawPath(
                    Path().apply {
                        moveTo(w * .2f, h * .7f)
                        lineTo(w * .25f, h * .35f)
                        cubicTo(w * .25f, h * .05f, w * .75f, h * .05f, w * .75f, h * .35f)
                        lineTo(
                            w * .8f,
                            h * .7f,
                        )
                        close()
                    },
                    tint,
                )
                drawCircle(tint, w * .09f, Offset(w * .5f, h * .86f))
            }
            "settings" -> {
                val center = Offset(w * .5f, h * .5f)
                val tooth = Path()
                repeat(32) { index ->
                    val angle = -PI / 2 + index * PI / 16
                    val radius = if (index % 4 < 2) .36f else .49f
                    val point =
                        Offset(
                            center.x + cos(angle).toFloat() * w * radius,
                            center.y + sin(angle).toFloat() * h * radius,
                        )
                    if (index == 0) tooth.moveTo(point.x, point.y) else tooth.lineTo(point.x, point.y)
                }
                tooth.close()
                drawPath(tooth, tint, style = Stroke(s))
                drawCircle(tint, w * .14f, center, style = Stroke(s))
            }
            "search" -> {
                drawCircle(tint, w * .3f, Offset(w * .4f, h * .4f), style = Stroke(s))
                line(.63f, .64f, .95f, .97f)
            }
            "accounts" -> {
                drawRoundRect(
                    tint,
                    Offset(w * .08f, h * .23f),
                    Size(w * .84f, h * .54f),
                    androidx.compose.ui.geometry
                        .CornerRadius(w * .08f),
                    style = Stroke(s),
                )
                line(.63f, .52f, .77f, .52f)
            }
            "favorites" -> {
                val outline = Path()
                repeat(10) { index ->
                    val angle = -PI / 2 + index * PI / 5
                    val radius = if (index % 2 == 0) .45f else .21f
                    val x = w * (.5f + radius * cos(angle).toFloat())
                    val y = h * (.5f + radius * sin(angle).toFloat())
                    if (index == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
                }
                outline.close()
                drawPath(outline, tint, style = Stroke(s))
            }
            "main" -> {
                line(.08f, .44f, .5f, .06f)
                line(.5f, .06f, .92f, .44f)
                line(.2f, .35f, .2f, .94f)
                line(.8f, .35f, .8f, .94f)
                line(.2f, .94f, .4f, .94f)
                line(.6f, .94f, .8f, .94f)
                line(.4f, .94f, .4f, .61f)
                line(.4f, .61f, .6f, .61f)
                line(.6f, .61f, .6f, .94f)
            }
            "markets" -> {
                repeat(3) { i ->
                    val x =
                        .15f + i * .28f
                    val top =
                        .65f - i * .2f
                    line(x, .94f, x, top)
                    line(x, top, x + .13f, top)
                    line(x + .13f, top, x + .13f, .94f)
                }
                line(.04f, .55f, .84f, .05f)
                line(.57f, .05f, .84f, .05f)
                line(.84f, .05f, .84f, .31f)
            }
            "portfolio" -> {
                drawRoundRect(
                    tint,
                    Offset(w * .08f, h * .2f),
                    Size(w * .84f, h * .67f),
                    androidx.compose.ui.geometry
                        .CornerRadius(w * .08f),
                    style = Stroke(s),
                )
                drawRoundRect(
                    tint,
                    Offset(w * .57f, h * .42f),
                    Size(w * .36f, h * .26f),
                    androidx.compose.ui.geometry
                        .CornerRadius(w * .04f),
                    style = Stroke(s),
                )
                drawCircle(tint, w * .025f, Offset(w * .68f, h * .55f))
                line(.15f, .2f, .71f, .06f)
                line(.71f, .06f, .83f, .2f)
            }
            "insights" -> {
                drawCircle(tint, w * .42f, style = Stroke(s))
                line(.5f, .08f, .5f, .92f)
                line(.08f, .35f, .5f, .52f)
            }
            "following" -> {
                val path = Path()
                repeat(10) { i ->
                    val angle =
                        -PI / 2 + i * PI / 5
                    val r =
                        if (i % 2 ==
                            0
                        ) {
                            w * .48
                        } else {
                            w * .21
                        }
                    ; val x =
                        w / 2 + cos(angle).toFloat() * r.toFloat()
                    val y =
                        h / 2 + sin(angle).toFloat() * r.toFloat()
                    if (i ==
                        0
                    ) {
                        path.moveTo(x, y)
                    } else {
                        path.lineTo(x, y)
                    }
                }
                path.close()
                drawPath(path, tint, style = Stroke(s))
            }
        }
    }
}

@Composable
private fun SearchButton(onSearch: () -> Unit) {
    Box(
        Modifier
            .size(MinimumTouchTarget)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onSearch)
            .semantics { contentDescription = "Search coins" }
            .testTag("search-coins"),
        contentAlignment = Alignment.Center,
    ) {
        ModelIcon("search", Modifier.size(24.dp), MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun AddButton(onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(MinimumTouchTarget)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onAdd)
            .semantics { contentDescription = "Add transaction" }
            .testTag("add-transaction"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp).background(colors.onSurface, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            ModelIcon("add", Modifier.size(22.dp), colors.surface)
        }
    }
}
