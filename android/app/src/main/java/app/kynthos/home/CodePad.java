package app.kynthos.home;

/** The keys of the TV code keypad and what they do to the typed code. Pure (no Android classes). */
final class CodePad {
    /** All a TV code can contain. */
    static final String KEYS = "1234567890ABCDEF";

    private CodePad() {}

    static boolean isKey(String key) {
        return key != null && key.length() == 1 && KEYS.contains(key);
    }

    static String add(String typed, String key) {
        return isKey(key) && !isFull(typed) ? typed + key : typed;
    }

    static String delete(String typed) {
        return typed.isEmpty() ? typed : typed.substring(0, typed.length() - 1);
    }

    static boolean isFull(String typed) {
        return typed.length() >= GoogleRemotePairing.CODE_LENGTH;
    }
}
