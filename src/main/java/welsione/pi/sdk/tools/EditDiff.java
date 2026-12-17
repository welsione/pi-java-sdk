package welsione.pi.sdk.tools;

/** Public diff/patch helpers (pi's {@code generateDiffString} / {@code generateUnifiedPatch}). */
public final class EditDiff {
    private EditDiff() {
    }

    public static String generateDiffString(String oldContent, String newContent) {
        return EditTool.generateDiffString(oldContent, newContent);
    }

    public static String generateUnifiedPatch(String path, String oldContent, String newContent) {
        return EditTool.generateUnifiedPatch(path, oldContent, newContent);
    }
}
