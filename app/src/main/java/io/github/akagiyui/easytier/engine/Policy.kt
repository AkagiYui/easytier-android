package io.github.akagiyui.easytier.engine

import io.github.akagiyui.easytier.model.Network
import io.github.akagiyui.easytier.model.Policy

internal data class Conditions(
    val interactive: Boolean,
    val plugged: Boolean,
    val percent: Int,
    val wifi: Boolean,
) {
    fun pause(p: Network): String? =
        when {
            p.wifi && !wifi -> "等待 Wi-Fi"
            p.policy == Policy.CHARGING && !plugged -> "等待充电"
            !plugged && p.minBattery > 0 && percent in 0..p.minBattery -> "电量低，已暂停"
            else -> null
        }

    fun saving(p: Network) =
        !interactive && !plugged && (p.policy == Policy.SMART || p.policy == Policy.IDLE)
}
