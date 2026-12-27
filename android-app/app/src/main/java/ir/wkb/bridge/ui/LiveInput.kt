package ir.wkb.bridge.ui

/**
 * Result of comparing the previous and the new content of the phone's text
 * field: [removed] characters were deleted at the edit point followed by
 * [inserted] characters. Used to mirror the phone's IME input on the laptop.
 */
data class LiveEdit(val removed: Int, val inserted: String)

object LiveInput {
    /**
     * Character diff between two versions of the same text field. Works on
     * full strings (not only appends) so IME word composition, autocorrect and
     * deletions in the middle of the text are mirrored as backspaces plus
     * re-inserted text.
     */
    fun diff(old: String, new: String): LiveEdit {
        if (old == new) return LiveEdit(0, "")
        val maxPrefix = minOf(old.length, new.length)
        var prefix = 0
        while (prefix < maxPrefix && old[prefix] == new[prefix]) prefix++
        // never split a surrogate pair at the left boundary
        if (prefix > 0 && Character.isHighSurrogate(old[prefix - 1]) &&
            (prefix >= old.length || Character.isLowSurrogate(old[prefix]))
        ) {
            prefix--
        }
        var suffix = 0
        while (suffix < old.length - prefix && suffix < new.length - prefix &&
            old[old.length - 1 - suffix] == new[new.length - 1 - suffix]
        ) {
            suffix++
        }
        // never split a surrogate pair at the right boundary
        if (suffix > 0 && old.length - suffix > prefix &&
            Character.isHighSurrogate(old[old.length - suffix - 1]) &&
            Character.isLowSurrogate(old[old.length - suffix])
        ) {
            suffix--
        }
        var removedStart = prefix
        var removedEnd = old.length - suffix
        var inserted = new.substring(prefix, new.length - suffix)
        // the inserted text must not start with the low half of a pair
        if (inserted.isNotEmpty() && prefix > 0 && Character.isLowSurrogate(inserted[0]) &&
            Character.isHighSurrogate(old[prefix - 1])
        ) {
            removedStart--
            inserted = old[removedStart] + inserted
        }
        val removedText = old.substring(removedStart, removedEnd)
        val removedCount = if (removedText.isEmpty()) 0 else removedText.codePointCount(0, removedText.length)
        return LiveEdit(removedCount, inserted)
    }

    /** Removes the last Unicode code point (keeps surrogate pairs intact). */
    fun dropLastCodePoint(text: String): String {
        if (text.isEmpty()) return text
        val lastIndex = text.length
        val codePoint = text.codePointBefore(lastIndex)
        return text.substring(0, lastIndex - Character.charCount(codePoint))
    }
}
