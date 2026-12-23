package com.example.gongbaiwan.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.gongbaiwan.game.TigerExperience
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView

/**
 * 舞台内容：圣诞雪夜 + 白虎宫百万 + 手势投喂互动
 */
@Composable
fun HomeVolume() {
    val experience = remember { TigerExperience() }

    DisposableEffect(experience) {
        onDispose { experience.dispose() }
    }

    // 每帧驱动老虎动作、飘雪和手势判断
    LaunchedEffect(experience) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last == 0L) last = now
                val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                experience.update(dt)
            }
        }
    }

    SpatialView(
        initial = { content, attachments ->
            experience.attach(content)
            attachments.entity("hud")?.let { entity ->
                entity.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(0f, 1.62f, -1.35f))
                }
                content.addEntity(entity)
            }
        },
        attachments = {
            AttachmentPanel(id = "hud") {
                HudPanel(experience)
            }
        },
    )
}

@Composable
private fun HudPanel(experience: TigerExperience) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .background(PicoTheme.colorScheme.fillTertiary)
            .padding(horizontal = 26.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "跟宫百万过圣诞",
                style = PicoTheme.typography.titleMedium,
                color = PicoTheme.colorScheme.labelPrimary,
            )
            Text(
                text = experience.tigerStateText,
                style = PicoTheme.typography.bodyMedium,
                color = PicoTheme.colorScheme.labelSecondary,
            )
        }

        Text(
            text = "抚摸 ${experience.petCount} 次 · 投喂 ${experience.feedCount} 次",
            style = PicoTheme.typography.bodyMedium,
            color = PicoTheme.colorScheme.labelPrimary,
        )

        Text(
            text = experience.tipText,
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.labelSecondary,
        )

        Text(
            text = "手势：摸脑袋 = 偏头蹭手，摸背 = 拱背回头，摸屁股 = 摇尾巴",
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.labelSecondary,
        )

        Text(
            text = "投喂：手柄激光对准肉排（肉会放大、指针变亮）扣扳机抓起，或手势捏合抓起；握到宫百万嘴边，一次只吃一块",
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.labelSecondary,
        )

        Text(
            text = "手柄：左摇杆移动，右摇杆转向　激光对准肉排扣扳机 = 抓肉，松开扳机 = 放下 / 抛出",
            style = PicoTheme.typography.bodySmall,
            color = PicoTheme.colorScheme.labelSecondary,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { experience.adjustViewHeight(0.12f) }) {
                Text(text = "视野升高", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.adjustViewHeight(-0.12f) }) {
                Text(text = "视野降低", style = PicoTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { experience.moveTigerSideways(-0.3f) }) {
                Text(text = "老虎左移", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.moveTigerSideways(0.3f) }) {
                Text(text = "老虎右移", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.moveTigerDepth(-0.3f) }) {
                Text(text = "老虎后退", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.moveTigerDepth(0.3f) }) {
                Text(text = "老虎靠前", style = PicoTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { experience.realignInFront() }) {
                Text(text = "视线正前方对齐", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.resetTigerPosition() }) {
                Text(text = "老虎位置重置", style = PicoTheme.typography.bodySmall)
            }
            Button(onClick = { experience.resetFood() }) {
                Text(text = "肉排重置", style = PicoTheme.typography.bodySmall)
            }
        }

        Text(
            text = experience.handStatusText,
            style = PicoTheme.typography.bodySmall,
            color = if (experience.handStatusText.contains("就绪")) {
                PicoTheme.colorScheme.labelSecondary
            } else {
                PicoTheme.colorScheme.error
            },
        )

        if (experience.holdingFood) {
            Text(
                text = "手上正在拿着肉",
                style = PicoTheme.typography.bodySmall,
                color = PicoTheme.colorScheme.labelPrimary,
            )
        }
    }
}
