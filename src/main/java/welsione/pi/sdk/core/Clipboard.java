package welsione.pi.sdk.core;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;

/** Clipboard helpers (pi's {@code utils/clipboard.ts}). */
public final class Clipboard {
    private Clipboard() {
    }

    /** Copy plain text to the system clipboard. Returns true on success. */
    public static boolean copyToClipboard(String text) {
        if (text == null) return false;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }
}
