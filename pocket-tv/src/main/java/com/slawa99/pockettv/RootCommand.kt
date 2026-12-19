package com.slawa99.pockettv

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

internal class RootCommandFailure(
    message: String, val diagnostic: String, val exitCode: Int? = null, val timedOut: Boolean = false
) : IllegalStateException(message)

private fun timingIntervals(output: String, prefix: String, count: Int): List<Long>? {
    val stamps = output.lineSequence().singleOrNull { it.startsWith(prefix) }
        ?.substringAfter(' ')?.split(' ')?.map { it.toDoubleOrNull() ?: return null } ?: return null
    if (stamps.size != count || stamps.any { !it.isFinite() || it < 0 } ||
        stamps.zipWithNext().any { (x,y) -> y < x || y-x > 300 }) return null
    return stamps.zipWithNext { x,y -> Math.round((y-x)*1000) }
}

internal fun videoWaitDetails(output: String): String? {
    val step = when (output.lineSequence().singleOrNull { it.startsWith("@@VIDEO_WAIT ") }?.substringAfter(' ')) {
        "preflight" -> "проверка модуля"
        "service" -> "проверка состояния сервиса"
        "select" -> "выбор стратегии"
        "start", "restart" -> "запуск модуля"
        "stop" -> "остановка служб"
        "network" -> "подготовка сети"
        "lists" -> "подготовка списков"
        "launch" -> "запуск служб"
        "readiness" -> "ожидание готовности"
        "finish" -> "завершение перезапуска"
        "confirm" -> "проверка активной стратегии"
        "rollback" -> "возврат выбора"
        else -> return null
    }
    val seconds = output.lineSequence().singleOrNull { it.startsWith("@@VIDEO_WAIT_SECONDS ") }
        ?.substringAfter(' ')?.toIntOrNull()?.takeIf { it in 0..30 } ?: return null
    return "Ожидание модуля перед восстановлением · $seconds с · этап при повторном обращении — $step"
}

internal fun videoTimings(output: String): String? {
    val times = timingIntervals(output, "@@VIDEO_TIMES ", 5) ?: return null
    val selector = when (output.lineSequence().singleOrNull { it.startsWith("@@VIDEO_SELECTOR ") }) {
        "@@VIDEO_SELECTOR atomic" -> " · быстрый выбор"
        "@@VIDEO_SELECTOR menu" -> " · через меню"
        "@@VIDEO_SELECTOR unchanged" -> " · уже выбрана"
        else -> ""
    }
    val detail = timingIntervals(output, "@@VIDEO_RESTART ", 6)?.let { t ->
        val stop = timingIntervals(output, "@@VIDEO_STOP ", 4)
            ?.takeIf { it.sum() <= t[0] + 1 }
            ?.let { " (процессы ${it[0]}, правила ${it[1]}, настройки ${it[2]} мс)" }.orEmpty()
        " · параллельная подготовка · остановка ${t[0]} мс$stop, сеть и настройки ${t[1]} мс, " +
            "списки после ожидания сети ${t[2]} мс, запуск служб ${t[3]} мс, готовность ${t[4]} мс"
    }.orEmpty()
    return "Подготовка ${times[0]} мс, выбор ${times[1]} мс, запуск и проверка ${times[2]} мс, возврат выбора ${times[3]} мс$selector$detail"
}

internal fun videoReply(action: String, target: String, output: String): String {
    val expected = when (action) {
        "try" -> setOf("ready", "no_service", "changed")
        "commit" -> setOf("committed", "changed")
        "restore-on", "restore-off" -> setOf("restored", "changed")
        else -> error("Неизвестная операция видеотеста.")
    }
    val record = output.lineSequence().filter { it.startsWith("@@VIDEO ") }.singleOrNull()
    return record?.removePrefix("@@VIDEO ")?.takeIf(expected::contains)
        ?: throw RootCommandFailure("Модуль не подтвердил переключение стратегии $target. Подробности в журнале.",
            "Видео: $action, $target; некорректный ответ Pocket:\n" + output.takeLast(1600))
}

/** Process I/O is separate from Android so EOF and timeout behaviour is tested. */
internal class RootCommand(private val start: (String) -> Process = {
    ProcessBuilder("su", "-c", it).redirectErrorStream(true).start()
}) {
    fun run(command: String, name: String, timeout: Long): String {
        val process = try { start(command) }
        catch (e: Exception) { throw IllegalStateException("Не удалось вызвать su. Проверьте Magisk и разрешение root для SV Pocket. ${e.message}", e) }
        // Every command is non-interactive. Leaving this pipe open lets a shell
        // or helper wait indefinitely for input that the app will never send.
        process.outputStream.close()
        val output = ByteArrayOutputStream()
        fun captured() = synchronized(output) { output.toString("UTF-8") }.trim()
        val reader = Thread({
            try {
                process.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) {
                            if (output.size() < 2_000_000) output.write(buffer, 0, minOf(count, 2_000_000 - output.size()))
                        }
                    }
                }
            } catch (_: Exception) { /* Process termination closes the stream. */ }
        }, "pocket-root-output").apply { isDaemon = true; start() }
        if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
            val partial = captured()
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            throw RootCommandFailure(timeoutMessage(name, timeout, partial),
                "Root command: $name; timeout: $timeout s\n${partial.takeLast(16000)}", timedOut = true)
        }
        reader.join(1500)
        val text = captured()
        if (process.exitValue() != 0) {
            val detail = text.lineSequence().filterNot { it.startsWith("@@") }.joinToString("\n").trim().takeLast(3000)
            throw RootCommandFailure(detail.ifEmpty {
                "Root-команда $name завершилась с кодом ${process.exitValue()}. Проверьте разрешение SV Pocket в Magisk."
            }, "Root command: $name; exit: ${process.exitValue()}\n${text.takeLast(16000)}", process.exitValue())
        }
        return text
    }

    companion object {
        fun timeoutMessage(command: String, seconds: Long, partial: String): String {
            if (command == "video-transition" && partial.lineSequence().any { it.startsWith("@@VIDEO_PHASE ") || it.startsWith("@@VIDEO_WAIT ") })
                return "Модуль не подтвердил завершение операции за $seconds с. Подробности в журнале."
            val phase = partial.lineSequence().lastOrNull { it.startsWith("@@PHASE ") }?.substringAfter(' ')
            val step = when (phase) {
                "root" -> "root-доступ получен"
                "update" -> "чтение состояния обновления"
                "module" -> "чтение данных модуля"
                "service" -> "чтение процессов модуля"
                "catalog" -> "чтение каталога стратегий"
                "results" -> "чтение сохранённых результатов"
                "complete" -> "ожидание завершения root-команды после получения данных"
                else -> "ожидание запуска root-команды; ответ от моста ещё не получен"
            }
            return "Проверка не завершилась за $seconds с. Этап: $step. " +
                if (phase == null) "Проверьте запрос разрешения SV Pocket в Magisk. Подробности: журнал ($command)."
                else "Подробности сохранены в журнале ($command)."
        }
    }
}
