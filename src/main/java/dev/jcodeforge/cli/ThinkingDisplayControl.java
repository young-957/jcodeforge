package dev.jcodeforge.cli;

/**
 * Runtime control for rendering provider-supplied thinking summaries.
 */
public interface ThinkingDisplayControl {
    boolean thinkingVisible();

    void setThinkingVisible(boolean visible);

    static ThinkingDisplayControl hidden() {
        return new ThinkingDisplayControl() {
            private boolean visible;

            @Override
            public boolean thinkingVisible() {
                return visible;
            }

            @Override
            public void setThinkingVisible(boolean visible) {
                this.visible = visible;
            }
        };
    }
}
