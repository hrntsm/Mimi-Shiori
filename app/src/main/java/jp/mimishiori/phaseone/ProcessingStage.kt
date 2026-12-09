package jp.mimishiori.phaseone

/**
 * 一回の録音で、元音声の保存に加えてどこまで処理を行うかの区分。
 * 録音開始時に選び、録音中や録音後に上位の段階へ変更しない。
 */
internal enum class ProcessingStage(val label: String, val description: String) {
    RECORD_ONLY("録音のみ", "文字起こし・翻訳をせず、元音声だけを保存します。"),
    ENGLISH_ONLY("英語文字起こしまで", "英語の文字起こしまで行い、日本語訳は作りません。"),
    TRANSLATE("日本語翻訳まで", "英語の文字起こしと日本語訳まで行います。");

    fun isAvailable(asr: Asr, asrAvailable: Set<Asr>, mt: MtModel, mtAvailable: Set<MtModel>): Boolean = when (this) {
        RECORD_ONLY -> true
        ENGLISH_ONLY -> asr != Asr.NONE && asr in asrAvailable
        TRANSLATE -> asr != Asr.NONE && asr in asrAvailable && mt in mtAvailable
    }

    companion object {
        fun maxAvailable(asr: Asr, asrAvailable: Set<Asr>, mt: MtModel, mtAvailable: Set<MtModel>): ProcessingStage = when {
            asr == Asr.NONE || asr !in asrAvailable -> RECORD_ONLY
            mt !in mtAvailable -> ENGLISH_ONLY
            else -> TRANSLATE
        }

        /**
         * 保存済みの選択が使えないときは、利用可能な最大段階へ戻す。
         * 保存がなければ自動選択として最大段階を使う。
         */
        fun effective(
            preference: ProcessingStage?,
            asr: Asr,
            asrAvailable: Set<Asr>,
            mt: MtModel,
            mtAvailable: Set<MtModel>,
        ): ProcessingStage {
            val max = maxAvailable(asr, asrAvailable, mt, mtAvailable)
            return if (preference == null || max.ordinal <= preference.ordinal) max else preference
        }
    }
}
