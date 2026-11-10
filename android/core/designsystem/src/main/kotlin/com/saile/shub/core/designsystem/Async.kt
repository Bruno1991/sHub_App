package com.saile.shub.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * Valor carregado de forma assíncrona e recarregado quando [keys] mudam.
 * Equivale a produceState com chaves, que dispara um falso positivo no lint (ProduceStateDoesNotAssignValue).
 */
@Composable
fun <T> rememberLoaded(initial: T, vararg keys: Any?, load: suspend () -> T): State<T> {
    val state = remember(*keys) { mutableStateOf(initial) }
    LaunchedEffect(*keys) { state.value = load() }
    return state
}
