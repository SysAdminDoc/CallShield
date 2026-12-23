package com.sysadmindoc.callshield.service.senior

import com.sysadmindoc.callshield.data.SeniorCareSettings
import kotlin.math.ceil

/**
 * What senior care does while one call rings, a phone call or a WhatsApp,
 * Telegram or Signal call: the louder ring, the spoken caller, the flash and
 * the strong vibration. Main thread only.
 *
 * Android's own volume-key silence has to keep working. PhoneWindowManager
 * answers a volume key during a ring by calling TelecomManager.silenceRinger()
 * and eats the key, so the ring volume never moves; Telecom's Ringer just stops
 * the ringtone. That's why the session watches for the ringtone player (an
 * active USAGE_NOTIFICATION_RINGTONE player) instead of the volume: once it's
 * been heard and goes away while the call still rings, the call was silenced.
 * From then on nothing here makes a sound or raises a volume again. The
 * vibration and the flash stay, as the request for this asked, since they're
 * how this person notices a call at all. The same test keeps speech and the
 * louder ring inside Android's quiet modes: with the ringer on Silent or
 * Vibrate, or Do Not Disturb holding the call back, no ringtone plays, so
 * nothing gets spoken or raised. The screen pulse (#53) follows the flash.
 *
 * A trusted person's own ring sound (#60) takes the spoken name's place: it
 * plays in the same slot, on the same stream, under the same rules. A sound
 * that won't play hands the slot back for the rest of the ring. An attention
 * sound (#53) shares the slot: the sound, then the name, and round again.
 *
 * "Softer at night" (#53) needs to know who's calling first, so a night ring
 * starts with [askingNight] on: it rings as the phone does by itself, and
 * nothing here speaks, flashes or touches the volume until [settleNight] says
 * which it is. A soft ring never flashes and stays at or under the cap. One
 * above the cap comes down once and the louder ring is off for that call; one
 * at or under it may climb, a step at a time, up to the cap. Only one of the
 * two ever writes the volume in one ring, so what they saved to put back is
 * always the person's own level.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class SeniorRingSession(
    private val settings: SeniorCareSettings,
    private val scheduler: Scheduler,
    private val clock: () -> Long,
    private val audio: RingAudio,
    private val memory: VolumeMemory,
    private val speaker: Speaker? = null,
    private val torch: Light? = null,
    private val haptics: Haptics? = null,
    private val screen: Light? = null,
    private var attention: ClipPlayer? = null,
    askNight: Boolean = false,
) {
    /** Whether this ring has to stay soft. */
    private enum class Night { NO, ASKING, SOFT }

    internal interface Scheduler {
        fun postDelayed(
            delayMillis: Long,
            task: () -> Unit,
        )

        fun cancelAll()
    }

    internal interface RingAudio {
        /** Whether a ringtone plays now: Telecom's for a phone call, the app's own for a VoIP call. */
        fun ringtonePlaying(): Boolean

        fun doNotDisturb(): Boolean

        fun ringVolume(): Int

        fun maxRingVolume(): Int

        fun setRingVolume(index: Int)
    }

    /** Where a raised or lowered ring volume is written down, so a process that dies mid-ring still puts it back. */
    internal interface VolumeMemory {
        fun save(
            from: Int,
            to: Int,
        )

        fun load(): Pair<Int, Int>?

        fun clear()
    }

    internal interface Speaker {
        /** Says [text] and calls [onDone] on the main thread when it's finished, failed or was stopped. */
        fun speak(
            text: String,
            onDone: () -> Unit,
        )

        fun stop()

        fun release()
    }

    internal interface Light {
        fun start()

        fun stop()
    }

    /** A trusted person's ring sound or an attention sound, one play at a time. */
    internal interface ClipPlayer {
        /** Plays once (capped), then calls [onDone] on the main thread: true when it played, false when it couldn't. */
        fun play(onDone: (Boolean) -> Unit)

        fun stop()

        fun release()
    }

    internal interface Haptics {
        fun startRing()

        fun stop()
    }

    private var startedAt = 0L
    private var started = false
    private var ended = false
    private var heardRinging = false
    private var silenced = false
    private var announcement: String? = null
    private var speaking = false
    private var speechStartedAt = 0L
    private var nextSpeechAt = 0L
    private var lit = false
    private var pulsing = false
    private var clip: ClipPlayer? = null

    // Whose turn it is in the slot: the attention sound's, or the spoken name's.
    private var attentionTurn = true
    private var vibrating = false
    private var escalatedFrom: Int? = null
    private var escalatedTo: Int? = null
    private var escalationStep = 1
    private var atTop = false
    private var escalationOff = false
    private var night = if (askNight) Night.ASKING else Night.NO

    val isSilenced: Boolean get() = silenced
    val isEnded: Boolean get() = ended

    /** Whether this ring still waits to hear if it has to stay soft. */
    val askingNight: Boolean get() = night == Night.ASKING && !ended

    fun start() {
        if (started) return
        started = true
        startedAt = clock()
        nextSpeechAt = startedAt + FIRST_SPEECH_DELAY_MS
        if (haptics != null && settings.vibrateStrongly) {
            // After Telecom's own ring vibration has started: a newer vibration of the same
            // importance replaces the one playing, so ours is the one that keeps going.
            scheduler.postDelayed(HAPTICS_DELAY_MS) {
                if (!ended) {
                    haptics.startRing()
                    vibrating = true
                }
            }
        }
        tick()
    }

    /** What to say about the caller, once the name lookup is back. */
    fun announce(text: String?) {
        announcement = text?.takeIf { it.isNotBlank() }
    }

    /** The caller's own ring sound, played in place of the spoken name. */
    fun useClip(player: ClipPlayer?) {
        if (ended) {
            player?.release()
            return
        }
        if (clip !== player) clip?.release()
        clip = player
        // The person's own sound has the slot to itself from here on.
        if (player != null) attention?.stop()
    }

    /** The answer to [askingNight], which counts once. A muted ring, or one the person silenced, is left as it is. */
    fun settleNight(soft: Boolean) {
        if (!askingNight) return
        night = if (soft) Night.SOFT else Night.NO
        if (soft && !silenced && lower(audio, memory, nightCap())) escalationOff = true
    }

    private fun nightCap(): Int = RingerFloor.capIndex(audio.maxRingVolume(), settings.nightCapPercent)

    /** Whether the person's ring sound, not speech, has the slot now. */
    val playsClip: Boolean get() = clip != null

    fun end() {
        if (ended) return
        ended = true
        scheduler.cancelAll()
        speaker?.release()
        clip?.release()
        clip = null
        attention?.release()
        attention = null
        speaking = false
        if (lit) torch?.stop()
        lit = false
        if (pulsing) screen?.stop()
        pulsing = false
        if (vibrating) haptics?.stop()
        vibrating = false
        restore(audio, memory)
    }

    private fun tick() {
        if (ended) return
        val now = clock()
        if (now - startedAt >= MAX_RING_MS) {
            // A ring this long means the end never reached us.
            end()
            return
        }
        val playing = audio.ringtonePlaying()
        if (playing) {
            heardRinging = true
        } else if (heardRinging && !silenced) {
            silence()
        }
        if (!silenced && heardRinging && night != Night.ASKING) {
            if (settings.ringLouder && !escalationOff && now - startedAt >= settings.escalateAfterSeconds * SECOND_MS) {
                stepUp()
            }
            if (playing) maybeSpeak(now)
        }
        if (night == Night.NO && (playing || !audio.doNotDisturb())) startLights()
        scheduler.postDelayed(TICK_MS) { tick() }
    }

    private fun startLights() {
        if (torch != null && settings.flash && !lit) {
            torch.start()
            lit = true
        }
        if (screen != null && settings.screenPulse && !pulsing) {
            screen.start()
            pulsing = true
        }
    }

    private fun silence() {
        silenced = true
        if (speaking) {
            speaker?.stop()
            clip?.stop()
            attention?.stop()
        }
        speaking = false
    }

    private fun maybeSpeak(now: Long) {
        val name = announcement.takeIf { speaker != null && settings.announceCaller }
        val sound = clip ?: attention?.takeIf { attentionTurn || name == null }
        if (sound == null && name == null) return
        if (speaking && now - speechStartedAt < SPEECH_TIMEOUT_MS) return
        if (now < nextSpeechAt) return
        speaking = true
        speechStartedAt = now
        attentionTurn = sound == null
        if (sound == null) {
            checkNotNull(speaker).speak(checkNotNull(name)) { slotFree(SPEECH_GAP_MS) }
            return
        }
        sound.play { played ->
            when {
                played -> slotFree(if (sound === attention && name != null) ATTENTION_GAP_MS else SPEECH_GAP_MS)

                // A file that won't play: whatever is next takes the slot at once.
                drop(sound) -> slotFree(0L)

                else -> slotFree(SPEECH_GAP_MS)
            }
        }
    }

    private fun slotFree(gapMillis: Long) {
        if (ended) return
        speaking = false
        nextSpeechAt = clock() + gapMillis
    }

    /** Lets [sound] go for the rest of the ring; false when it had already gone. */
    private fun drop(sound: ClipPlayer): Boolean {
        if (ended) return false
        when (sound) {
            clip -> clip = null
            attention -> attention = null
            else -> return false
        }
        sound.release()
        return true
    }

    /**
     * One step of the louder ring, then holding it there. A ring pulled back
     * below ours while the ringtone still plays goes back up (#67): a volume key
     * silences the ringtone instead of turning it down, so that drop isn't the
     * person asking for quiet.
     */
    private fun stepUp() {
        val current = audio.ringVolume()
        val soft = night == Night.SOFT
        val max = if (soft) nightCap() else audio.maxRingVolume()
        val ours = escalatedTo
        if (ours == null) {
            // Nothing to raise from a muted ring, and nothing above the top.
            if (current <= 0 || current >= max) {
                escalationOff = true
                return
            }
            escalatedFrom = current
            escalationStep = if (soft) 1 else ceil((max - current) / ESCALATION_STEPS.toDouble()).toInt().coerceAtLeast(1)
        } else if (current > ours || current <= 0) {
            // Turned up past ours, or muted outright: theirs stands.
            escalationOff = true
            return
        }
        val next =
            when {
                ours == null -> current + escalationStep
                atTop -> ours
                else -> ours + escalationStep
            }.coerceAtMost(max)
        if (next == current && next == ours) return
        audio.setRingVolume(next)
        escalatedTo = next
        memory.save(escalatedFrom ?: current, next)
        if (next >= max) atTop = true
    }

    companion object {
        const val TICK_MS = 500L
        const val SECOND_MS = 1_000L
        const val HAPTICS_DELAY_MS = 1_500L
        const val FIRST_SPEECH_DELAY_MS = 2_000L
        const val SPEECH_GAP_MS = 4_000L

        /** The name follows the attention sound closely, then the ringtone gets its [SPEECH_GAP_MS] to be heard. */
        const val ATTENTION_GAP_MS = 1_000L
        const val SPEECH_TIMEOUT_MS = 15_000L
        const val ESCALATION_STEPS = 6
        const val MAX_RING_MS = 3 * 60_000L

        /** Brings a ring volume above [cap] down to it, written down first so [restore] can put it back; false when it wasn't. */
        fun lower(
            audio: RingAudio,
            memory: VolumeMemory,
            cap: Int,
        ): Boolean {
            val current = audio.ringVolume()
            if (current <= cap) return false
            memory.save(current, cap)
            audio.setRingVolume(cap)
            return true
        }

        /**
         * Puts a ring volume this aid raised or lowered back where it was, unless
         * someone has moved it since. A muted ringer reads 0 whatever its level is,
         * and setting one would unmute it, so that waits for a later try.
         */
        fun restore(
            audio: RingAudio,
            memory: VolumeMemory,
        ) {
            val (from, to) = memory.load() ?: return
            if (to > 0 && audio.ringVolume() <= 0) return
            memory.clear()
            if (audio.ringVolume() == to) audio.setRingVolume(from)
        }
    }
}
