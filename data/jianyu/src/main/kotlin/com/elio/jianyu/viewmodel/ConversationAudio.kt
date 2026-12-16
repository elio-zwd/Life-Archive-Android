package com.elio.jianyu.viewmodel

import android.app.Application
import android.widget.Toast
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.elio.jianyu.audio.AudioPlaybackManager
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.domain.Message
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.storage.jianyuCacheDir
import com.elio.jianyu.storage.ownedAudioFile
import com.elio.jianyu.telemetry.PrivacySafeLogger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class ConversationAudio(
    private val application: Application,
    private val scope: CoroutineScope,
    private val chatRepo: ChatRepository,
    private val _errorMessage: MutableStateFlow<String?>,
) {
    val currentPlayingMessageId = AudioPlaybackManager.currentPlayingMessageId
    val isAudioPlaying = AudioPlaybackManager.isPlaying
    val allAudioMessages: StateFlow<List<Message>> = chatRepo.audioMessages.stateIn(
        scope = scope,
        started = SharingStarted.Lazily,
        initialValue = emptyList()
    )

    fun playOrSynthesizeTts(message: Message, voiceName: String) {
        val context = application.applicationContext
        val audioFilePath = message.audioFilePath
        if (!audioFilePath.isNullOrBlank()) {
            AudioPlaybackManager.playAudio(context, message.id, audioFilePath)
            return
        }

        scope.launch {
            if (!AiManager.keys(context, AiProvider.GEMINI).hasAvailableKeys()) {
                _errorMessage.value = "无法播放语音：无可用 API Key"
                return@launch
            }

            val tempWavFile = File(context.jianyuCacheDir, "tts_${message.id}.wav")
            try {
                PrivacySafeLogger.d("RoundtableViewModel", "Starting TTS synthesis")
                val path = com.elio.jianyu.network.GeminiLiveAudioTransport.generateTtsWav(
                    context = context,
                    sessionId = message.chatId,
                    text = message.text,
                    voiceName = voiceName,
                    outputFile = tempWavFile
                )
                chatRepo.updateMessageAudio(message.id, path, "wav", tempWavFile.length())
                AudioPlaybackManager.playAudio(context, message.id, path)
                enqueueTranscodeWork(message.id, path)
            } catch (error: Exception) {
                PrivacySafeLogger.e("RoundtableViewModel", "TTS synthesis failed", error)
                Toast.makeText(context, "语音合成失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enqueueTranscodeWork(messageId: Long, wavPath: String) {
        val context = application.applicationContext
        if (context.ownedAudioFile(wavPath) == null) {
            _errorMessage.value = "见域音频不可用，请重新生成。"
            return
        }
        val inputData = workDataOf("message_id" to messageId, "wav_path" to wavPath)
        val request = OneTimeWorkRequestBuilder<com.elio.jianyu.audio.AudioTranscodeWorker>().addTag("jianyu-transcode")
            .setInputData(inputData)
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    fun deleteAudio(message: Message) {
        scope.launch(Dispatchers.IO) {
            if (AudioPlaybackManager.currentPlayingMessageId.value == message.id) {
                AudioPlaybackManager.stopAudio()
            }
            message.audioFilePath?.let { application.ownedAudioFile(it)?.delete() }
            chatRepo.updateMessageAudio(message.id, null, null, 0L)
        }
    }

    fun triggerTranscode(messageId: Long, wavPath: String) {
        enqueueTranscodeWork(messageId, wavPath)
    }
}
