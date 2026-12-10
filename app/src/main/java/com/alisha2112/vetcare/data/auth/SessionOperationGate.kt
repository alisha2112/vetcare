package com.alisha2112.vetcare.data.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Операцію відхилено: її сесія вже завершується або замінена. */
class StaleSessionException : IllegalStateException("Сесія операції вже неактуальна")

/**
 * Узгоджує локальні операції з переходами сесії (однаково придатний
 * для ViewModel і майбутніх фонових задач).
 *
 * Операція виконується під «орендою» конкретного loginId. Перехід сесії
 * спершу [close] (нові оренди одразу відхиляються), потім [awaitDrained]
 * (дочікується завершення вже розпочатих), і лише після цього публікує
 * новий стан. Тож операція або повністю завершується до logout/зміни
 * акаунта, або відхиляється як застаріла.
 *
 * Без взаємоблокувань: усередині оренди не можна звертатися до
 * SessionManager чи мережі — лише до локальних сховищ (Room, файли).
 */
class SessionOperationGate {

    private val lock = Any()
    private var openLoginId: String? = null // guarded by lock
    private val inFlight = MutableStateFlow(0) // змінюється лише під lock

    fun open(loginId: String) = synchronized(lock) { openLoginId = loginId }

    /** Закриває прийом нових операцій. Не блокує. */
    fun close() = synchronized(lock) { openLoginId = null }

    /** Закриває, лише якщо відкрита саме сесія [loginId]. */
    fun closeIf(loginId: String): Boolean = synchronized(lock) {
        (openLoginId == loginId).also { if (it) openLoginId = null }
    }

    suspend fun awaitDrained() {
        inFlight.first { it == 0 }
    }

    /** @throws StaleSessionException якщо сесія [loginId] уже не приймає операцій. */
    suspend fun <T> withLease(
        loginId: String,
        precondition: () -> Boolean = { true },
        block: suspend () -> T
    ): T {
        synchronized(lock) {
            if (openLoginId != loginId || !precondition()) throw StaleSessionException()
            inFlight.value += 1
        }
        try {
            return block()
        } finally {
            synchronized(lock) { inFlight.value -= 1 }
        }
    }
}
