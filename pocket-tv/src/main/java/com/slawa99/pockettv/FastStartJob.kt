package com.slawa99.pockettv

// Fast start is owned by Pocket. No package-replacement receiver or persisted
// job runs SV Pocket or requests root when Android replaces this APK.
enum class FastStartResult(val wire: String, val label: String) {
    APPLIED("applied", "включён"), ALREADY_ON("already_on", "уже включён"),
    DEFERRED("deferred", "модуль занят"), UNSUPPORTED("unsupported", "неподдерживаемый модуль"),
    UNAVAILABLE("unavailable", "нет активного модуля"), FAILED("failed", "не применён"),
    OPTED_OUT("opted_out", "выбран обычный запуск")
}
