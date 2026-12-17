package com.slawa99.pockettv

/** Reports about an external player must never come from the embedded player. */
internal enum class TvOutcome(val label: String) {
    ERROR("Ошибка плеера"),
    LOADING("Чёрный экран или загрузка"),
    SOUND_ONLY("Звук есть, картинки нет"),
    COVERS("Нет обложек"),
    OK("Обычный ролик работает"),
    SHORT("Shorts работает"),
    PROFILE("С аккаунтом работает, без входа — нет")
}

internal data class TvTrial(val name: String, val catalog: String, val mode: String,
    val network: Long, val boot: Long, val started: Long, val elapsed: Long, val version: String) {
    // A reference is valid for one subsequent run under the same conditions.
    fun follows(other: TvTrial): Boolean = network!=0L && catalog.isNotBlank() &&
        copy(started=other.started,elapsed=other.elapsed)==other &&
        started-other.started in 1L..900_000L && elapsed-other.elapsed in 1L..900_000L &&
        kotlin.math.abs((started-other.started)-(elapsed-other.elapsed))<3_000L

    fun sameSetup(m: ModuleInfo, active: Long, stamp: Long, installed: String) =
        name == m.selected && catalog.isNotBlank() && catalog == m.catalogId &&
            m.service == "running" && name in m.strategyNames && mode == m.tvTcp &&
            network != 0L && network == active && boot == stamp && version == installed

    fun current(m: ModuleInfo, active: Long, stamp: Long, now: Long, uptime: Long, installed: String) =
        sameSetup(m,active,stamp,installed) &&
            now-started in 0L..300_000L && uptime-elapsed in 0L..300_000L &&
            kotlin.math.abs((now-started)-(uptime-elapsed)) < 3000L
}

/** Parse only allowlisted aggregate fields. A failed or empty log is never a successful check. */
internal data class TvEvidence(val log: String, val rule: String, val udp: String,
    val signals: Map<String,Int>, val groups: Map<String,Int>) {
    companion object {
        private val codecTags = setOf("AVC","VP9","AV1","AAC","OPUS")
        private val opened = codecTags.map { "OPENED_"+it }.toSet()
        private val notes = opened + setOf("MC_OTHER","MC_RETRY","MC_SURFACE","MC_RELEASE")
        private val connection = setOf("DNS","TLS","QUIC","RESET","TIMEOUT","ROUTE","VIDEO_HOST","NET_IO")
        private val keys = codecTags + notes + connection + setOf("DECODE","DRM","HTTP403","HTTP429","HTTP5XX",
            "AUDIO_OUT","STREAM","MC_AUDIO","MC_VIDEO","MC_RESOURCE","MC_INIT","MC_CONFIG","MC_START","MC_CODEC")
        fun displayReport(saved: String): String {
            if (!saved.startsWith("SV Pocket 1.4.4 ·") || "DECODE=" !in saved) return saved
            return saved.substringBefore("\nПроверьте вывод изображения.")+
                "\nВ 1.4.4 счётчик DECODE включал предупреждения. Для уточнения повторите проверку YouTube TV."
        }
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
    // Only the same allowlisted counters used by the report can be reloaded.
    fun referenceWire(): String = buildString {
        appendLine("@@TV_LOG $log")
        signals.forEach { (key,n) -> if (key in keys && n>0) appendLine("@@TV_SIGNAL $key $n") }
    }

    private fun noNewErrors(reference: TvEvidence?) = log=="read" && reference!=null && reference.log=="read" &&
        signals.keys.all { it in notes || it in reference.signals }

    fun allowAlternatives(outcome: TvOutcome, reference: TvEvidence?=null): Boolean {
        if (outcome==TvOutcome.SHORT || outcome==TvOutcome.PROFILE) return false
        if (outcome==TvOutcome.OK || outcome==TvOutcome.SOUND_ONLY) return false
        if (signals.keys.any { it in setOf("DRM","HTTP403","HTTP429","HTTP5XX") }) return false
        if (reference != null && noNewErrors(reference)) return false
        return signals.keys.any { it in connection } || outcome==TvOutcome.COVERS
    }

    private fun repeatedIssue(local: String) = codecTags.firstOrNull { tag ->
        tag in signals && local.split("  ").any { part ->
            part.substringBefore('=')==tag && part.substringAfter('=') in
                setOf("OPEN","CONFIG","START","OUTPUT","RESOURCE","TIMEOUT","CRASH","NO_DECODER")
        }
    }

    fun advice(outcome: TvOutcome, local: String="", reference: TvEvidence?=null): String {
        val issue=repeatedIssue(local)
        return when {
            outcome==TvOutcome.PROFILE -> "Откройте YouTube с аккаунтом или попробуйте SmartTube. Стратегия и режим подключения сохранены."
            outcome==TvOutcome.SHORT -> "Нажмите «Проверить YouTube TV» ещё раз и откройте обычный ролик. Сравнение будет в одном отчёте."
            outcome==TvOutcome.OK -> "Вы подтвердили воспроизведение в приложении YouTube."
            "HTTP429" in signals -> "Запросы ограничены (HTTP 429). Прервите повторные попытки и проверьте позже."
            noNewErrors(reference) && outcome==TvOutcome.ERROR ->
                "По сравнению с Shorts новых кодов ошибки нет. Сравните этот ролик с аккаунтом и в гостевом режиме."
            "HTTP403" in signals -> "Есть отказ сервера (HTTP 403). Проверьте этот ролик в другой сети."
            "HTTP5XX" in signals -> "Есть ошибка сервера. Попробуйте позже или через другую сеть."
            "DNS" in signals -> "YouTube сообщил об ошибке DNS. Сравните с другой сетью."
            "TLS" in signals -> "Ошибка защищённого соединения. Проверьте дату и время приставки."
            "DRM" in signals -> "В журнале есть ошибка защиты контента. Проверьте другой открытый ролик."
            "MC_RESOURCE" in signals -> "Декодеру не хватило ресурсов. Перезапустите приставку и откройте YouTube первым."
            "AUDIO_OUT" in signals -> "Есть ошибка вывода звука. Если включена передача звука без обработки, попробуйте стерео PCM."
            "DECODE" in signals && issue!=null -> "YouTube сообщил об ошибке $issue. Образец $issue на приставке тоже не прошёл. Перезагрузите приставку и повторите проверку."
            "DECODE" in signals && "MC_AUDIO" in signals && "MC_VIDEO" !in signals ->
                "Есть ошибка декодирования аудио. Проверьте другой ролик со стандартной звуковой дорожкой."
            "DECODE" in signals && "MC_VIDEO" in signals -> "Есть ошибка видеодекодера. Если меню доступно, выберите 480p и сравните."
            "DECODE" in signals -> "YouTube сообщил об ошибке декодера. Тип потока неизвестен. Сравните с другим роликом."
            outcome==TvOutcome.SOUND_ONLY -> "Если меню доступно, выберите 480p. Проверьте, появилось ли изображение."
            "STREAM" in signals -> "Плеер не распознал поток. Проверьте другой ролик."
            rule=="incomplete" -> "Режим TCP включён, но модуль не подтвердил правила. Проверьте обход."
            signals.keys.any { it in connection } -> "В журнале есть сетевые ошибки. Сравните этот ролик на другом подключении."
            log=="unavailable" -> "Журнал недоступен. Сравните один ролик с аккаунтом и без входа."
            signals.keys.any { it in notes && it !in opened } -> "Нет явной ошибки декодера. Сравните один ролик с аккаунтом и без входа."
            else -> "Причина пока неясна. Сравните один ролик с аккаунтом и без входа."
        }
    }

    fun report(v: TvTrial, outcome: TvOutcome, local: String="", reference: TvEvidence?=null): String = buildString {
        appendLine("YouTube TV ${v.version} · ${v.name} · TCP ${v.mode}")
        appendLine("Ответ пользователя · ${outcome.label}")
        val summary=signals.filterKeys { it !in notes }.toSortedMap().entries.joinToString { "${it.key}=${it.value}" }
        appendLine("Журнал YouTube · ${logLabel()} · " + summary.ifEmpty { "нет распознанных кодов" })
        val other=signals.filterKeys { it in notes && it !in opened }.toSortedMap().entries.joinToString { "${it.key}=${it.value}" }
        if (other.isNotEmpty()) appendLine("Прочие сообщения · $other")
        val formats=signals.keys.filter { it in opened }.map { it.removePrefix("OPENED_") }.sorted()
        if (formats.isNotEmpty()) appendLine("Созданы декодеры · "+formats.joinToString())
        if (reference!=null && outcome!=TvOutcome.SHORT) {
            val short=reference.signals.toSortedMap().entries.joinToString { "${it.key}=${it.value}" }
            appendLine("Рабочий Shorts · ${reference.logLabel()}"+if (short.isEmpty()) "" else " · $short")
            if (log=="read" && reference.log=="read") {
                val extra=(signals.keys-reference.signals.keys-notes).sorted()
                appendLine("Новые коды относительно Shorts · "+extra.joinToString().ifEmpty { "нет" })
            } else appendLine("Недостаточно данных для сравнения журналов")
        }
        if (local.isNotEmpty()) appendLine("Без сети · $local")
        if (v.mode=="on") appendLine("Правило TCP · $rule · UDP 443, отклонено с запуска правила (IPv4/IPv6) · $udp")
        val key=groups[v.name]
        if (key!=null) appendLine("Совпадений правила TCP Google в каталоге, включая текущую · ${groups.values.count { it==key }}")
        append(advice(outcome,local,reference))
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
