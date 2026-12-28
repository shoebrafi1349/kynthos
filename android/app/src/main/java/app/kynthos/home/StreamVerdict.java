package app.kynthos.home;

/**
 * How the stream is doing, in one word and a 0 to 100 score for the panel's ring (round 80), from the stream's own
 * measured delay and loss. Pure Java so it can be tested.
 */
final class StreamVerdict {
    enum Word { GREAT, OKAY, POOR, WAITING }

    final Word word;
    /** 0 to 100: how full the ring is. */
    final int score;

    private StreamVerdict(Word word, int score) {
        this.word = word;
        this.score = score;
    }

    /** Delay under 20 ms and loss under 1 percent is Great; past 60 ms or 5 percent loss is Poor. Negative delay means no numbers yet. */
    static StreamVerdict of(int rttMs, float lossPercent) {
        if (rttMs < 0) return new StreamVerdict(Word.WAITING, 0);
        float delayPart = Math.max(0f, Math.min(1f, 1f - (rttMs - 10f) / 90f));
        float lossPart = Math.max(0f, Math.min(1f, 1f - lossPercent / 8f));
        int score = Math.round(100f * (0.6f * delayPart + 0.4f * lossPart));
        Word w;
        if (rttMs > 60 || lossPercent > 5f) w = Word.POOR;
        else if (rttMs < 20 && lossPercent < 1f) w = Word.GREAT;
        else w = Word.OKAY;
        return new StreamVerdict(w, score);
    }

    /** "Great", "Okay", "Poor" or "Waiting", as the chip says it. */
    String label() {
        switch (word) {
            case GREAT: return "Great";
            case OKAY: return "Okay";
            case POOR: return "Poor";
            default: return "Waiting";
        }
    }
}
