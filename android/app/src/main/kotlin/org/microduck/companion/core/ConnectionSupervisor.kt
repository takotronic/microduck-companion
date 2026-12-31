/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ConnectionPhase {
  IDLE,
  CONNECTING,
  CONNECTED,
  RECONNECTING,
  OFFLINE,
}

data class ConnectionSupervisorState(
  val phase: ConnectionPhase = ConnectionPhase.IDLE,
  val attempt: Int = 0,
  val nextRetryDelayMs: Long = 0L,
  val autoReconnectEnabled: Boolean = true,
  val lastErrorDe: String = "",
)

/**
 * Explicit reconnection state machine wrapping [ConnectionBackoff] (`1s -> 2s -> 4s -> 8s -> 16s -> max 30s`).
 *
 * Safety invariant:
 * - ALWAYS invokes [onCancelMotionJobs] on disconnect, stop, and before every reconnect attempt.
 * - NEVER queues, buffers, or replays prior motion commands across disconnects or reconnects.
 */
class ConnectionSupervisor(
  private val backoff: ConnectionBackoff = ConnectionBackoff(initialDelayMs = 1_000L, maxDelayMs = 30_000L),
  private val onCancelMotionJobs: () -> Unit = {},
  private val delayFn: suspend (Long) -> Unit = { delay(it) },
  private val onStateChanged: ((ConnectionSupervisorState) -> Unit)? = null,
) {
  private val lock = Any()
  private val _state = MutableStateFlow(ConnectionSupervisorState())
  val state: StateFlow<ConnectionSupervisorState> = _state.asStateFlow()

  private var reconnectJob: Job? = null
  private var lastScope: CoroutineScope? = null
  private var lastConnectAttempt: (suspend (attempt: Int) -> Result<Unit>)? = null

  fun currentState(): ConnectionSupervisorState = _state.value

  fun notifyConnecting(attempt: Int = 0) {
    updateState {
      it.copy(
        phase = ConnectionPhase.CONNECTING,
        attempt = attempt,
        nextRetryDelayMs = 0L,
      )
    }
  }

  /**
   * Marks the connection as established, cancels any reconnect loop, and resets [ConnectionBackoff].
   */
  fun notifyConnected() {
    val jobToCancel: Job?
    synchronized(lock) {
      jobToCancel = reconnectJob
      reconnectJob = null
      backoff.reset()
    }
    jobToCancel?.cancel()
    updateState {
      it.copy(
        phase = ConnectionPhase.CONNECTED,
        attempt = 0,
        nextRetryDelayMs = 0L,
        lastErrorDe = "",
      )
    }
  }

  /**
   * Handles a connection loss.
   * ALWAYS cancels active motion jobs immediately; optionally starts exponential auto-reconnect
   * if enabled and a coroutine scope + connect callback are available.
   */
  fun notifyDisconnected(
    reasonDe: String = "Verbindung zur Ente verloren",
    scope: CoroutineScope? = null,
    connectAttempt: (suspend (attempt: Int) -> Result<Unit>)? = null,
  ) {
    cancelMotionJobsSafely()

    val resolvedScope: CoroutineScope?
    val resolvedAttempt: (suspend (Int) -> Result<Unit>)?
    val autoEnabled: Boolean
    synchronized(lock) {
      if (scope != null) lastScope = scope
      if (connectAttempt != null) lastConnectAttempt = connectAttempt
      resolvedScope = lastScope
      resolvedAttempt = lastConnectAttempt
      autoEnabled = _state.value.autoReconnectEnabled
    }

    if (autoEnabled && resolvedScope != null && resolvedAttempt != null) {
      startAutoReconnect(
        scope = resolvedScope,
        connectAttempt = resolvedAttempt,
        initialErrorDe = reasonDe,
      )
    } else {
      val jobToCancel: Job?
      synchronized(lock) {
        jobToCancel = reconnectJob
        reconnectJob = null
      }
      jobToCancel?.cancel()
      updateState {
        it.copy(
          phase = ConnectionPhase.OFFLINE,
          nextRetryDelayMs = 0L,
          lastErrorDe = reasonDe,
        )
      }
    }
  }

  /**
   * Starts the exponential-backoff reconnection coroutine loop.
   * ALWAYS cancels all active motion jobs before reconnecting and never replays old motion commands.
   */
  fun startAutoReconnect(
    scope: CoroutineScope,
    connectAttempt: suspend (attempt: Int) -> Result<Unit>,
    initialErrorDe: String = "",
  ) {
    cancelMotionJobsSafely()

    val previousJob: Job?
    val autoEnabled: Boolean
    synchronized(lock) {
      lastScope = scope
      lastConnectAttempt = connectAttempt
      previousJob = reconnectJob
      reconnectJob = null
      autoEnabled = _state.value.autoReconnectEnabled
    }
    previousJob?.cancel()

    if (!autoEnabled) {
      updateState {
        it.copy(
          phase = ConnectionPhase.OFFLINE,
          nextRetryDelayMs = 0L,
          lastErrorDe = initialErrorDe.ifBlank { it.lastErrorDe },
        )
      }
      return
    }

    val job = scope.launch {
      var latestError = initialErrorDe
      try {
        while (isActive && _state.value.autoReconnectEnabled) {
          val delayMs: Long
          val attemptNum: Int
          synchronized(lock) {
            delayMs = backoff.nextDelayMs()
            attemptNum = backoff.attemptCount()
          }

          updateState {
            it.copy(
              phase = ConnectionPhase.RECONNECTING,
              attempt = attemptNum,
              nextRetryDelayMs = delayMs,
              lastErrorDe = latestError,
            )
          }

          delayFn(delayMs)

          if (!isActive || !_state.value.autoReconnectEnabled) {
            break
          }

          // Safety invariant: always cancel any lingering motion jobs right before reconnect.
          cancelMotionJobsSafely()

          updateState {
            it.copy(
              phase = ConnectionPhase.CONNECTING,
              attempt = attemptNum,
              nextRetryDelayMs = 0L,
              lastErrorDe = latestError,
            )
          }

          val result = try {
            connectAttempt(attemptNum)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Result.failure(e)
          }

          if (result.isSuccess) {
            synchronized(lock) {
              backoff.reset()
              reconnectJob = null
            }
            updateState {
              it.copy(
                phase = ConnectionPhase.CONNECTED,
                attempt = 0,
                nextRetryDelayMs = 0L,
                lastErrorDe = "",
              )
            }
            return@launch
          }

          latestError = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
            ?: "Wiederverbindung fehlgeschlagen (Versuch $attemptNum)"
        }

        if (_state.value.phase != ConnectionPhase.CONNECTED && _state.value.phase != ConnectionPhase.IDLE) {
          updateState {
            it.copy(
              phase = ConnectionPhase.OFFLINE,
              nextRetryDelayMs = 0L,
              lastErrorDe = latestError,
            )
          }
        }
      } catch (e: CancellationException) {
        throw e
      } finally {
        synchronized(lock) {
          if (reconnectJob === coroutineContext[Job]) {
            reconnectJob = null
          }
        }
      }
    }

    synchronized(lock) {
      reconnectJob = job
    }
  }

  /**
   * Enables or disables automatic reconnection. Disabling immediately cancels any pending retry.
   */
  fun setAutoReconnect(enabled: Boolean) {
    val jobToCancel: Job?
    synchronized(lock) {
      jobToCancel = if (!enabled) {
        val j = reconnectJob
        reconnectJob = null
        j
      } else {
        null
      }
    }
    jobToCancel?.cancel()

    updateState { current ->
      val nextPhase = if (!enabled && current.phase == ConnectionPhase.RECONNECTING) {
        ConnectionPhase.OFFLINE
      } else {
        current.phase
      }
      current.copy(
        phase = nextPhase,
        nextRetryDelayMs = if (!enabled) 0L else current.nextRetryDelayMs,
        autoReconnectEnabled = enabled,
      )
    }
  }

  /**
   * Stops reconnection completely, cancels motion jobs, resets backoff, and returns to [ConnectionPhase.IDLE].
   */
  fun stop() {
    val jobToCancel: Job?
    synchronized(lock) {
      jobToCancel = reconnectJob
      reconnectJob = null
      backoff.reset()
    }
    jobToCancel?.cancel()
    cancelMotionJobsSafely()
    updateState {
      it.copy(
        phase = ConnectionPhase.IDLE,
        attempt = 0,
        nextRetryDelayMs = 0L,
        lastErrorDe = "",
      )
    }
  }

  private fun cancelMotionJobsSafely() {
    runCatching { onCancelMotionJobs() }
  }

  private fun updateState(transform: (ConnectionSupervisorState) -> ConnectionSupervisorState) {
    val next = synchronized(lock) {
      val updated = transform(_state.value)
      _state.value = updated
      updated
    }
    runCatching { onStateChanged?.invoke(next) }
  }
}
