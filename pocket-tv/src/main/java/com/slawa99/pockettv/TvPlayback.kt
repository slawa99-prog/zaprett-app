package com.slawa99.pockettv

/** Reports about an external player must never come from the embedded player. */
internal enum class TvOutcome(val label: String) {
    ERROR("Ошибка плеера"),
    LOADING("Чёрный экран или загрузка"),
    SOUND_ONLY("Звук есть, картинки нет"),
    COVERS("Нет обложек"),
    OK("Обложки и видео работают")
}

internal data class TvTrial(val name: String, val catalog: String, val mode: String,
    val network: Long, val boot: Long, val started: Long, val elapsed: Long, val version: String) {
    fun current(m: ModuleInfo, active: Long, stamp: Long, now: Long, uptime: Long, installed: String) =
        name == m.selected && catalog.isNotBlank() && catalog == m.catalogId &&
            m.service == "running" && name in m.strategyNames && mode == m.tvTcp &&
            network != 0L && network == active && boot == stamp && version == installed &&
            now-started in 0L..300_000L && uptime-elapsed in 0L..300_000L &&
            kotlin.math.abs((now-started)-(uptime-elapsed)) < 3000L
}

/** Parse only allowlisted aggregate fields. A failed or empty log is never a successful check. */
internal data class TvEvidence(val log: String, val rule: String, val udp: String,
    val signals: Map<String,Int>, val groups: Map<String,Int>) {
    companion object {
        private val keys = setOf("DECODE","DRM","HTTP403","HTTP429","HTTP5XX","DNS","TLS","QUIC","RESET","TIMEOUT","ROUTE","VIDEO_HOST")
        fun parse(wire: String, m: ModuleInfo): TvEvidence {
            val lines = wire.lines()
            fun field(key: String) = lines.singleOrNull { it.startsWith("@@$key ") }?.substringAfter(' ')
            val log = field("TV_LOG")?.takeIf { it in setOf("read","empty") } ?: "unavailable"
            val rule = field("TV_RULE")?.takeIf { it in setOf("ok","incomplete") } ?: "?"
            val udp = field("TV_UDP")?.takeIf { it.matches(Regex("""(\d{1,20}|\?)/(\d{1,20}|\?)""")) } ?: "?/?"
            val signals = linkedMapOf<String,Int>()
            val profiles = linkedMapOf<String,Int>()
            for (line in lines) {
                val parts=line.split(' ',limit=3)
                if (parts.size != 3) continue
                if (parts[0]=="@@TV_SIGNAL" && parts[1] in keys && log=="read") {
                    parts[2].toIntOrNull()?.takeIf { it>0 }?.let { signals[parts[1]]=it }
                }
                if (parts[0]=="@@PROFILE" && parts[2] in m.strategyNames) {
                    parts[1].toIntOrNull()?.takeIf { it in 1..1000 }?.let { profiles[parts[2]]=it }
                }
            }
            return TvEvidence(log,rule,udp,signals,if(field("PROFILE_END")=="ok") profiles else emptyMap())
        }
    }

    private fun logLabel() = when (log) {
        "read" -> "прочитан"
        "empty" -> "записей нет"
        else -> "недоступен"
    }
    fun advice(outcome: TvOutcome): String = when {
        outcome==TvOutcome.OK -> "Вы подтвердили воспроизведение в приложении YouTube."
        outcome==TvOutcome.SOUND_ONLY || "DECODE" in signals -> "Проверьте вывод изображения. Выберите качество 480p и попробуйте ещё один ролик."
        "DRM" in signals -> "В журнале есть ошибка защиты контента. Проверьте другой открытый ролик."
        "HTTP429" in signals -> "Запросы ограничены (HTTP 429). Прервите повторные попытки и проверьте позже."
        "HTTP403" in signals -> "Есть отказ сервера (HTTP 403). Проверьте этот ролик в другой сети."
        "HTTP5XX" in signals -> "Есть ошибка сервера. Попробуйте позже или через другую сеть."
        "DNS" in signals -> "YouTube сообщил об ошибке DNS. Сравните с другой сетью."
        "TLS" in signals -> "Ошибка защищённого соединения. Проверьте дату и время приставки."
        rule=="incomplete" -> "Режим TCP включён, но модуль не подтвердил правила. Проверьте обход."
        signals.isNotEmpty() -> "YouTube сообщил о проблеме с подключением. Сравните с другой сетью или другим вариантом."
        log=="unavailable" -> "Коды YouTube недоступны на этой прошивке. Сравните с другой сетью."
        else -> "YouTube не записал распознанную причину. Проверьте этот же ролик на другом подключении."
    }
    fun report(v: TvTrial, outcome: TvOutcome): String = buildString {
        appendLine("YouTube TV ${v.version} · ${v.name} · TCP ${v.mode}")
        appendLine("Ответ пользователя · ${outcome.label}")
        appendLine("Журнал YouTube · ${logLabel()} · " + signals.entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "нет распознанных кодов" })
        if (v.mode=="on") appendLine("Правило TCP · $rule · UDP 443, отклонено с запуска правила (IPv4/IPv6) · $udp")
        val key=groups[v.name]
        if (key!=null) appendLine("Совпадений правила TCP Google в каталоге, включая текущую · ${groups.values.count { it==key }}")
        append(advice(outcome))
    }

    // One representative of each distinct configured Google TCP rule. This is
    // not proof that the module matched that rule on any particular connection.
    fun alternatives(m: ModuleInfo, s: TestSnapshot, failed: Set<String>, embedded: Set<String>): List<String> {
        if (m.selected !in groups || s.active || m.service!="running") return emptyList()
        val excluded=(failed+m.selected).mapNotNullTo(mutableSetOf()) { groups[it] }
        val candidates=if (VideoRank.reusable(s,m)) {
            s.ranked.filter { it.fraction>0.0 }.sortedWith(compareByDescending<ProbeResult> { it.fraction }
                .thenBy { it.name in embedded }).map { it.name }
        } else m.strategies
        return candidates.asSequence().filter { it in m.strategyNames && it in groups &&
            groups[it]?.let { id -> id !in excluded }==true && PocketProtocol.safeName(it) }.distinctBy { groups[it] }.take(5).toList()
    }
}
