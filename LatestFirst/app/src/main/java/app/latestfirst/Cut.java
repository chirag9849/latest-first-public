package app.latestfirst;

/** Where to cut a text short without splitting an emoji (or any other two-char letter) in half. */
final class Cut {
    private Cut() {
    }

    /** {@code max}, or one less when the char before it is the first half of a pair whose second half is at it. */
    static int end(CharSequence s, int max) {
        if (max <= 0 || max >= s.length()) return Math.max(0, Math.min(max, s.length()));
        return Character.isHighSurrogate(s.charAt(max - 1)) && Character.isLowSurrogate(s.charAt(max)) ? max - 1 : max;
    }
}
